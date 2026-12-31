package com.hippo.ehviewer.spider

import com.hippo.ehviewer.spider.SpiderQueen.Companion.STATE_FAILED
import com.hippo.ehviewer.spider.SpiderQueen.Companion.STATE_FINISHED
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Keep speculative work in viewport order until a slot opens, not in the semaphore's FIFO. */
internal class PageFetchQueue(
    private val scope: CoroutineScope,
    private val slots: Int,
    private val smartPreload: Boolean,
    private val pageCount: () -> Int,
    private val getPageState: (Int) -> Int,
    private val failed: (Int, Throwable) -> Unit,
    private val completeLocal: suspend (Int) -> Boolean = { false },
    private val preloadLimit: () -> Int = { Int.MAX_VALUE },
    private val fetch: suspend (index: Int, force: Boolean, skipHath: Boolean, receiving: () -> Unit) -> Unit,
) {
    private val size get() = pageCount()
    private fun isStateDone(state: Int) = state == STATE_FAILED || state == STATE_FINISHED
    private val mFetcherJobMap = hashMapOf<Int, Job>()
    private val waitingForSlot = hashSetOf<Int>()
    private val receiving = hashSetOf<Int>()
    private val mForegroundPages = linkedSetOf<Int>()
    private val mSemaphore = Semaphore(slots)
    private var book: DownloadWindow? = null
    private var preloadOrder = emptyList<Int>()
    private var parallelPreload = false
    private var readerVisible = true
    private var nearestPage: Int? = null
    private var consecutiveFailures = 0
    private var rateLimited = false

    private var limitEpoch = 0L
    fun pausePreloads() = synchronized(mFetcherJobMap) {
        rateLimited = true
        limitEpoch++
    }

    fun cancelRequest(index: Int) {
        synchronized(mFetcherJobMap) {
            if (!mForegroundPages.remove(index)) return
            // Don't refill from the old viewport between unbinding and the next onViewport.
            preloadOrder = emptyList()
            if (index in waitingForSlot && (book == null || mFetcherJobMap.size > slots)) {
                mFetcherJobMap[index]?.cancel()
            }
        }
    }

    fun enterDownloadMode() = synchronized(mFetcherJobMap) {
        book = DownloadWindow(size, slots)
        fillDownloadSlots()
    }

    private fun fillDownloadSlots() {
        val window = book ?: return
        while (scope.coroutineContext[Job]?.isActive == true) {
            val index = window.next(mFetcherJobMap.keys, mForegroundPages, preloadOrder) {
                isStateDone(getPageState(it))
            } ?: return
            doLaunchDownloadJob(index, false)
        }
    }

    fun exitDownloadMode() = synchronized(mFetcherJobMap) {
        book = null
        consecutiveFailures = 0
        mFetcherJobMap.toList().forEach { (index, job) ->
            if (index !in mForegroundPages) job.cancel()
        }
        fillPreloads()
    }

    fun readerStopped(): List<Int> = synchronized(mFetcherJobMap) {
        preloadOrder = emptyList()
        val pages = mForegroundPages.toList()
        mForegroundPages.clear()
        if (book == null) mFetcherJobMap.values.toList().forEach { it.cancel() }
        pages
    }

    fun setReaderVisible(visible: Boolean) = synchronized(mFetcherJobMap) {
        if (readerVisible != visible) {
            readerVisible = visible
            if (visible) fillPreloads()
        }
    }

    fun updateRAList(
        list: List<Int>,
        cancelBounds: Pair<Int, Int>,
        parallel: Boolean = false,
        nearest: Int? = list.firstOrNull(),
    ) {
        synchronized(mFetcherJobMap) {
            // A cached first neighbor still consumes the metered window.
            nearestPage = nearest
            parallelPreload = parallel
            preloadOrder = list
            if (book != null) return
            // A neighboring page may still be waiting for headers. If a visible page is
            // queued, yield even inside the new window, but never tear down an image body.
            var excess = (mFetcherJobMap.size - slots).coerceAtLeast(0)
            mFetcherJobMap.toList().forEach { (i, job) ->
                if (i in mForegroundPages || i in receiving) return@forEach
                if (excess > 0 || i !in cancelBounds.first..cancelBounds.second) {
                    job.cancel()
                    excess--
                }
            }
            fillPreloads()
        }
    }

    private fun fillPreloads() {
        if (!readerVisible || book != null || preloadOrder.isEmpty() || mFetcherJobMap.size >= slots) return
        if (scope.coroutineContext[Job]?.isActive != true) return
        if (rateLimited) return
        if (smartPreload) {
            if (consecutiveFailures >= 2) return
            if (mForegroundPages.any { it in mFetcherJobMap }) return
        }
        // Keep a foreground slot. A single failed page is skipped, not retried.
        val spare = (slots - 1).coerceAtLeast(1)
        val limit = when {
            !smartPreload -> spare
            parallelPreload && consecutiveFailures == 0 -> minOf(2, spare)
            else -> 1
        }
        var background = mFetcherJobMap.keys.count { it !in mForegroundPages }
        for (page in preloadOrder) {
            if (background >= limit || mFetcherJobMap.size >= slots) return
            if (page in mFetcherJobMap || page in mForegroundPages || isStateDone(getPageState(page))) continue
            doLaunchDownloadJob(page, false)
            background++
        }
    }

    fun clearRAList() {
        synchronized(mFetcherJobMap) {
            book = null
            preloadOrder = emptyList()
            mFetcherJobMap.toList().forEach { (_, job) ->
                job.cancel()
            }
            mForegroundPages.clear()
        }
    }

    private fun doLaunchDownloadJob(index: Int, force: Boolean) {
        val state = getPageState(index)
        if (!force && state == STATE_FINISHED) return
        val currentJob = mFetcherJobMap[index]
        val skipHath = force && currentJob?.isActive == true
        if (force || currentJob?.isActive != true) {
            val startedAt = limitEpoch
            val startedInBook = book
            val speculative = startedInBook == null && index !in mForegroundPages
            val job = scope.launch(start = CoroutineStart.LAZY) {
                currentJob?.join()
                runCatching {
                    if (!force && completeLocal(index)) return@launch
                    mSemaphore.withPermit {
                        val owner = currentCoroutineContext()[Job]!!
                        // A slow local miss or slot wait can outlive the viewport's policy snapshot.
                        // Query Android on the worker, never under the queue lock.
                        val budget = if (speculative && smartPreload) preloadLimit() else Int.MAX_VALUE
                        synchronized(mFetcherJobMap) {
                            owner.ensureActive()
                            waitingForSlot.remove(index)
                            if (speculative && book == null && index !in mForegroundPages &&
                                (!readerVisible || budget == 0 || budget == 1 && index != nearestPage)
                            ) {
                                // Retire atomically before a promotion can join this job. Its completion
                                // must not immediately refill the same ineligible page in a loop.
                                mFetcherJobMap.remove(index)
                                return@launch
                            }
                        }
                        fetch(index, force, skipHath) {
                            synchronized(mFetcherJobMap) {
                                owner.ensureActive()
                                receiving.add(index)
                            }
                        }
                    }
                }.onFailure {
                    if (it is CancellationException) throw it
                    currentCoroutineContext().ensureActive()
                    failed(index, it)
                }
            }
            mFetcherJobMap[index] = job
            if (force) currentJob?.cancel()
            receiving.remove(index)
            waitingForSlot.add(index)
            job.invokeOnCompletion { failure ->
                synchronized(mFetcherJobMap) {
                    if (mFetcherJobMap[index] === job) {
                        mFetcherJobMap.remove(index)
                        waitingForSlot.remove(index)
                        receiving.remove(index)
                        val activeBook = book
                        if (activeBook != null) {
                            // A read (or an earlier download window) may finish after this
                            // window reset its state and skipped the still-active index.
                            if (failure is CancellationException ||
                                failure == null && startedInBook !== activeBook && !isStateDone(getPageState(index))
                            ) activeBook.revisit(index)
                            fillDownloadSlots()
                        } else {
                            when (getPageState(index)) {
                                STATE_FAILED -> consecutiveFailures++
                                STATE_FINISHED -> {
                                    consecutiveFailures = 0
                                    if (startedAt == limitEpoch && index in mForegroundPages) rateLimited = false
                                }
                            }
                            fillPreloads()
                        }
                    }
                }
            }
            job.start()
        }
    }

    fun launch(index: Int, force: Boolean = false) {
        check(index in 0 until size)
        synchronized(mFetcherJobMap) {
            mForegroundPages.add(index)
            doLaunchDownloadJob(index, force)
        }
    }

    suspend fun await(index: Int) {
        while (true) {
            val fetcher = synchronized(mFetcherJobMap) { mFetcherJobMap[index] } ?: return
            fetcher.join()
            if (synchronized(mFetcherJobMap) { mFetcherJobMap[index] === fetcher }) return
        }
    }

    fun recoverMissing(index: Int, reset: () -> Unit): Boolean = synchronized(mFetcherJobMap) {
        if (book != null || index !in mForegroundPages || getPageState(index) != STATE_FINISHED) return false
        reset()
        doLaunchDownloadJob(index, false)
        true
    }
}
