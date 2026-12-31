/*
 * Copyright 2016 Hippo Seven
 * Rewrite with Kotlin coroutines, Tarsin Norbin 2023
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.spider

import android.util.Log
import androidx.annotation.IntDef
import androidx.collection.LongSparseArray
import androidx.collection.set
import com.hippo.ehviewer.EhApplication.Companion.okHttpClient as plainTextOkHttpClient
import com.hippo.ehviewer.GetText
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhEngine
import com.hippo.ehviewer.client.EhRequestBuilder
import com.hippo.ehviewer.client.EhUrl
import com.hippo.ehviewer.client.EhUtils.isMPVAvailable
import com.hippo.ehviewer.client.data.GalleryInfo
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.ehviewer.client.exception.QuotaExceededException
import com.hippo.ehviewer.client.parser.GalleryDetailParser
import com.hippo.ehviewer.client.parser.GalleryPageUrlParser
import com.hippo.ehviewer.gallery.currentPreloadLimit
import com.hippo.image.Image
import com.hippo.network.StatusCodeException
import com.hippo.unifile.UniFile
import com.hippo.util.ExceptionUtils
import com.hippo.util.launchIO
import com.hippo.util.runSuspendCatching
import java.io.EOFException
import java.net.ProtocolException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.coroutines.executeAsync

class SpiderQueen private constructor(val galleryInfo: GalleryInfo, localStart: Boolean) : CoroutineScope {
    override val coroutineContext = Dispatchers.IO + Job()

    @Volatile
    lateinit var mPageStateArray: IntArray
    lateinit var mSpiderInfo: SpiderInfo

    val mSpiderDen: SpiderDen = SpiderDen(galleryInfo)
    private val mPageStateLock = Any()
    private val mDownloadedPages = AtomicInteger(0)
    private val mFinishedPages = AtomicInteger(0)
    private val mSpiderListeners: MutableList<OnSpiderListener> = ArrayList()

    private var mOldDownloadDir: UniFile? = null
    private var mOldHashMap: MutableMap<String, Int>? = null
    // References are changed under queenLock, read by the IO workers.
    @Volatile
    private var mReadReference = 0
    @Volatile
    private var mDownloadReference = 0
    private var prepareFailed = false // guarded by mSpiderListeners

    fun addOnSpiderListener(listener: OnSpiderListener) {
        // A cold prepare can finish between obtainSpiderQueen and listener registration.
        val failed = synchronized(mSpiderListeners) {
            mSpiderListeners.add(listener)
            prepareFailed
        }
        if (failed) listener.onPrepareFailed()
    }

    fun removeOnSpiderListener(listener: OnSpiderListener) {
        synchronized(mSpiderListeners) { mSpiderListeners.remove(listener) }
    }

    private fun notifyGetPages(pages: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onGetPages(pages) }
        }
    }

    fun notifyGet509(index: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach { it.onGet509(index) }
        }
    }

    fun notifyPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageDownload(
                    index,
                    contentLength,
                    receivedSize,
                    bytesRead,
                )
            }
        }
    }

    private fun notifyPageSuccess(index: Int) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageSuccess(
                    index,
                    mFinishedPages.get(),
                    mDownloadedPages.get(),
                    mPageStateArray.size,
                )
            }
        }
    }

    private fun notifyPageFailure(index: Int, error: String?) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onPageFailure(
                    index,
                    error,
                    mFinishedPages.get(),
                    mDownloadedPages.get(),
                    mPageStateArray.size,
                )
            }
        }
    }

    private fun notifyAllPageDownloaded() {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onFinish(
                    mFinishedPages.get(),
                    mDownloadedPages.get(),
                    mPageStateArray.size,
                )
            }
        }
        mSpiderInfo.upgradeFrom = null
    }

    fun notifyGetImageSuccess(index: Int, image: Image) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onGetImageSuccess(index, image)
            }
        }
    }

    fun notifyGetImageFailure(index: Int, error: String) {
        synchronized(mSpiderListeners) {
            mSpiderListeners.forEach {
                it.onGetImageFailure(index, error)
            }
        }
    }

    private var downloadMode = false
    val isReady
        get() = this::mSpiderInfo.isInitialized && this::mPageStateArray.isInitialized

    @Synchronized
    private fun updateMode() {
        if (!isReady) return
        val mode: Int = if (mDownloadReference > 0) {
            MODE_DOWNLOAD
        } else {
            MODE_READ
        }
        mSpiderDen.mode = mode

        // Update download page
        val intoDownloadMode = mode == MODE_DOWNLOAD
        if (intoDownloadMode && !downloadMode) {
            // Clear download state
            synchronized(mPageStateLock) {
                val temp: IntArray = mPageStateArray
                var i = 0
                val n = temp.size
                while (i < n) {
                    val oldState = temp[i]
                    if (STATE_DOWNLOADING != oldState) {
                        temp[i] = STATE_NONE
                    }
                    i++
                }
                mDownloadedPages.lazySet(0)
                mFinishedPages.lazySet(0)
            }
            mWorkerScope.queue.enterDownloadMode()
        } else if (!intoDownloadMode && downloadMode) {
            mWorkerScope.queue.exitDownloadMode()
        }
        downloadMode = intoDownloadMode
    }

    private fun resetStates() {
        synchronized(mPageStateLock) {
            if (this::mPageStateArray.isInitialized) {
                mPageStateArray.fill(STATE_NONE)
            }
            mDownloadedPages.set(0)
            mFinishedPages.set(0)
        }
        mWorkerScope.queue.clearRAList()
    }

    private fun setMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference++
            MODE_DOWNLOAD -> mDownloadReference++
        }
        check(mDownloadReference <= 1) { "mDownloadReference can't more than 1" }
    }

    private fun clearMode(@Mode mode: Int) {
        when (mode) {
            MODE_READ -> mReadReference--
            MODE_DOWNLOAD -> mDownloadReference--
        }
        check(!(mReadReference < 0 || mDownloadReference < 0)) { "Mode reference < 0" }
    }

    @Volatile
    private var resetDuringPrepare = false

    private val prepareJob = launchIO {
        try {
            doPrepare(localStart)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Gallery preparation failed", e)
        } finally {
            if (!isReady) failPrepare()
        }
    }

    // Adapted from xb2016's upstream d82829b: detach before awaitReady returns.
    // Each current owner still releases its own reference, possibly after a successor opens.
    private fun failPrepare() {
        synchronized(queenLock) {
            if (sQueenMap[galleryInfo.gid] === this) sQueenMap.remove(galleryInfo.gid)
        }
        val listeners = synchronized(mSpiderListeners) {
            prepareFailed = true
            mSpiderListeners.toList()
        }
        listeners.forEach { it.onPrepareFailed() }
    }

    private suspend fun doPrepare(localStart: Boolean) {
        ProgressFiles.await(galleryInfo.gid)
        mSpiderDen.downloadDir = SpiderDen.getGalleryDownloadDir(galleryInfo.gid)?.takeIf { it.isDirectory }
        // The detail check and cold start are separate IO operations. A disappeared
        // or replaced local mapping must not turn this launch into a network fetch.
        mSpiderInfo = if (localStart) {
            localSpiderInfo(mSpiderDen.downloadDir, galleryInfo.gid, galleryInfo.token, rejectMismatch = true)
                ?.takeIf { it.pages > 0 } ?: return
        } else {
            readSpiderInfoFromLocal() ?: readSpiderInfoFromInternet() ?: return
        }
        mPageStateArray = IntArray(mSpiderInfo.pages)
        if (resetDuringPrepare) putStartPage(0)
        prepareUpgrade(localStart)
        notifyGetPages(mSpiderInfo.pages)
    }

    private suspend fun prepareUpgrade(localStart: Boolean) {
        mOldDownloadDir = mSpiderInfo.upgradeFrom?.let { gid ->
            SpiderDen.getGalleryDownloadDir(gid)?.takeIf { it.isDirectory }
        }
        mOldDownloadDir?.findFile(SPIDER_INFO_FILENAME)?.let { oldSpiderInfoFile ->
            val oldSpiderInfo = readFromUniFile(oldSpiderInfoFile)
            if (oldSpiderInfo != null && oldSpiderInfo.gid == mSpiderInfo.upgradeFrom) {
                if (!localStart && oldSpiderInfo.pTokenMap.size != oldSpiderInfo.pages) {
                    getPTokenFromMultiPageViewer(
                        oldSpiderInfo.gid,
                        oldSpiderInfo.token!!,
                        oldSpiderInfo,
                    )
                    if (oldSpiderInfo.pTokenMap.size == oldSpiderInfo.pages) {
                        oldSpiderInfo.saveToUniFile(oldSpiderInfoFile)
                    }
                }
                mOldHashMap = oldSpiderInfo.pTokenMap.entries.associateBy({ it.value }, { it.key }).toMutableMap()
            }
        }
    }

    suspend fun awaitReady(): Boolean {
        prepareJob.join()
        return isReady
    }

    // A decoded first page bypasses the worker queue. Preserve save/extension
    // semantics without completing an unrelated active download or force retry.
    @Synchronized
    internal fun acceptDecodedStart(page: Int): Boolean {
        if (page !in 0 until size || startPage.coerceIn(0, size - 1) != page) return false
        if (mDownloadReference == 0 && mSpiderDen.mode == MODE_READ && getPageState(page) == STATE_NONE) {
            updatePageState(page, STATE_FINISHED)
        }
        return true
    }

    suspend fun awaitStartPage(): Int {
        prepareJob.join()
        if (!isReady) return 0
        return mSpiderInfo.startPage
    }

    private fun stop() {
        cancel()
        if (isReady) ProgressFiles.write(galleryInfo.gid, ::writeSpiderInfoToLocal)
    }

    val size
        get() = mPageStateArray.size

    fun forceRequest(index: Int) {
        request(index, true)
    }

    fun request(index: Int) {
        request(index, false)
    }

    private fun getPageState(index: Int): Int {
        synchronized(mPageStateLock) {
            return if (index >= 0 && index < mPageStateArray.size) {
                mPageStateArray[index]
            } else {
                STATE_NONE
            }
        }
    }

    fun cancelRequest(index: Int) {
        mWorkerScope.cancelDecode(index)
    }

    fun readerStopped() {
        val hasReader = synchronized(mSpiderListeners) { mSpiderListeners.any { it is ReaderListener } }
        if (!hasReader && isReady) mWorkerScope.readerStopped()
    }

    fun preloadPages(pages: List<Int>, pair: Pair<Int, Int>, parallel: Boolean, nearest: Int?) {
        mWorkerScope.queue.updateRAList(pages, pair, parallel, nearest)
    }

    internal fun setReaderVisible(visible: Boolean) {
        mWorkerScope.queue.setReaderVisible(visible)
    }

    private fun request(index: Int, force: Boolean) {
        // Get page state
        val state = getPageState(index)

        // Fix state for force
        if (force && state == STATE_FINISHED || state == STATE_FAILED) {
            // Update state to none at once
            updatePageState(index, STATE_NONE)
        }
        mWorkerScope.launch(index, force)
    }

    suspend fun downloadOriginal(index: Int, dir: UniFile, filename: String): UniFile? {
        val pToken = getPToken(index) ?: return null
        val pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
        val originImageUrl = EhEngine.getGalleryPage(pageUrl, mSpiderInfo.gid, mSpiderInfo.token)
            .originImageUrl ?: return save(index, dir, filename)
        return runSuspendCatching {
            val targetImageUrl = EhEngine.getOriginalImageUrl(originImageUrl, pageUrl)
            mSpiderDen.saveImageFromUrl(targetImageUrl, pageUrl, dir, filename)
        }.onFailure {
            Log.e(TAG, "Error", it)
        }.getOrNull()
    }

    fun save(index: Int, file: UniFile): Boolean {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            false
        } else {
            mSpiderDen.saveToUniFile(index, file)
        }
    }

    fun save(index: Int, dir: UniFile, filename: String): UniFile? {
        val state = getPageState(index)
        if (STATE_FINISHED != state) {
            return null
        }
        val ext = mSpiderDen.getExtension(index)
        return mSpiderDen.saveToDirectory(index, dir, if (ext != null) "$filename.$ext" else filename)
    }

    fun getExtension(index: Int): String? {
        val state = getPageState(index)
        return if (STATE_FINISHED != state) {
            null
        } else {
            mSpiderDen.getExtension(index)
        }
    }

    val startPage: Int
        get() = mSpiderInfo.startPage

    fun putStartPage(page: Int) {
        mSpiderInfo.startPage = page
    }

    private fun readSpiderInfoFromLocal(): SpiderInfo? =
        localSpiderInfo(mSpiderDen.downloadDir, galleryInfo.gid, galleryInfo.token)

    private suspend fun readSpiderInfoFromInternet(): SpiderInfo? {
        val url = EhUrl.getGalleryDetailUrl(
            galleryInfo.gid,
            galleryInfo.token,
            0,
            false,
            GET_FULL_HASH,
        )
        val request = EhRequestBuilder(url, EhUrl.referer).build()
        return runSuspendCatching {
            plainTextOkHttpClient.newCall(request).executeAsync().use { response ->
                val body = response.body.string()
                val pages = GalleryDetailParser.parsePages(body)
                val spiderInfo = SpiderInfo(galleryInfo.gid, galleryInfo.token, pages)
                readPreviews(body, 0, spiderInfo)
                spiderInfo
            }
        }.onFailure {
            Log.e(TAG, "Error", it)
        }.getOrNull()
    }

    private suspend fun getPTokenFromMultiPageViewer(gid: Long, token: String, spiderInfo: SpiderInfo) {
        if (!isMPVAvailable) return
        runSuspendCatching {
            EhEngine.getPTokenFromMultiPageViewer(
                gid,
                token,
                GET_FULL_HASH,
            ).forEachIndexed { index, pToken ->
                spiderInfo.pTokenMap[index] = pToken
            }
        }.onFailure {
            Log.e(TAG, "Error", it)
        }
    }

    private suspend fun getPTokenFromMultiPageViewer(index: Int): String? {
        getPTokenFromMultiPageViewer(galleryInfo.gid, galleryInfo.token!!, mSpiderInfo)
        return mSpiderInfo.pTokenMap[index]
    }

    private suspend fun getPTokenFromInternet(index: Int): String? {
        // Check previewIndex
        val previewIndex = if (mSpiderInfo.previewPerPage >= 0) {
            (index / mSpiderInfo.previewPerPage).coerceAtMost(mSpiderInfo.previewPages.takeIf { it > 0 }?.minus(1) ?: Int.MAX_VALUE)
        } else {
            0
        }
        val url = EhUrl.getGalleryDetailUrl(
            galleryInfo.gid,
            galleryInfo.token,
            previewIndex,
            false,
            GET_FULL_HASH,
        )
        val request = EhRequestBuilder(url, EhUrl.referer).build()
        return runSuspendCatching {
            plainTextOkHttpClient.newCall(request).executeAsync().use { response ->
                val body = response.body.string()
                readPreviews(body, previewIndex, mSpiderInfo)
                mSpiderInfo.pTokenMap[index]
            }
        }.getOrElse {
            Log.e(TAG, "Error", it)
            null
        }
    }

    suspend fun getPToken(index: Int): String? {
        if (index !in 0 until size) return null
        return mSpiderInfo.pTokenMap[index]
            ?: getPTokenFromMultiPageViewer(index)
            ?: getPTokenFromInternet(index)
            // Preview size may changed, so try to get pToken twice
            ?: getPTokenFromInternet(index)
    }

    @Synchronized
    private fun writeSpiderInfoToLocal() {
        if (!isReady) return
        mSpiderDen.downloadDir?.run { createFile(SPIDER_INFO_FILENAME)?.also { mSpiderInfo.saveToUniFile(it) } }
        mSpiderInfo.saveToCache()
    }

    private fun isStateDone(state: Int): Boolean = state == STATE_FINISHED || state == STATE_FAILED

    fun updatePageState(index: Int, @State state: Int, error: String? = null) {
        var oldState: Int
        synchronized<Unit>(mPageStateLock) {
            oldState = mPageStateArray[index]
            mPageStateArray[index] = state
            if (!isStateDone(oldState) && isStateDone(state)) {
                mDownloadedPages.incrementAndGet()
            } else if (isStateDone(oldState) && !isStateDone(state)) {
                mDownloadedPages.decrementAndGet()
            }
            if (oldState != STATE_FINISHED && state == STATE_FINISHED) {
                mFinishedPages.incrementAndGet()
            } else if (oldState == STATE_FINISHED && state != STATE_FINISHED) {
                mFinishedPages.decrementAndGet()
            }
        }

        // Notify listeners
        if (state == STATE_FAILED) {
            notifyPageFailure(index, error)
        } else if (state == STATE_FINISHED) {
            notifyPageSuccess(index)
        }
        if (mDownloadedPages.get() == size) notifyAllPageDownloaded()
    }

    @IntDef(MODE_READ, MODE_DOWNLOAD)
    @Retention
    annotation class Mode

    @IntDef(STATE_NONE, STATE_DOWNLOADING, STATE_FINISHED, STATE_FAILED)
    @Retention(AnnotationRetention.SOURCE)
    annotation class State
    interface OnSpiderListener {
        fun onPrepareFailed() {}
        fun onGetPages(pages: Int)
        fun onGet509(index: Int)
        fun onPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int)
        fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int)
        fun onPageFailure(index: Int, error: String?, finished: Int, downloaded: Int, total: Int)
        fun onFinish(finished: Int, downloaded: Int, total: Int)
        fun onGetImageSuccess(index: Int, image: Image?)
        fun onGetImageFailure(index: Int, error: String?)
    }

    interface ReaderListener : OnSpiderListener

    private val mWorkerScope = object {
        val queue: PageFetchQueue = PageFetchQueue(
            this@SpiderQueen, Settings.downloadThreadCount.coerceAtLeast(1), Settings.smartPreload,
            { size }, ::getPageState,
            { index, failure -> updatePageState(index, STATE_FAILED, ExceptionUtils.getReadableString(failure)) },
            completeLocal = { index ->
                val mode = mSpiderDen.mode
                if (!mSpiderDen.containsExistingImage(index, mode)) {
                    false
                } else {
                    val context = currentCoroutineContext()
                    synchronized(this@SpiderQueen) {
                        context.ensureActive()
                        if (mSpiderDen.mode == mode) {
                            updatePageState(index, STATE_FINISHED)
                            true
                        } else {
                            false
                        }
                    }
                }
            },
            preloadLimit = ::currentPreloadLimit,
            fetch = ::doInJob,
        )
        private val pTokenLock = Mutex()
        private var showKey: String? = null
        private val showKeyLock = Mutex()
        private val mDownloadDelay = Settings.downloadDelay.milliseconds
        private var lastRequestTime = TimeSource.Monotonic.markNow()

        fun cancelDecode(index: Int) {
            queue.cancelRequest(index)
            decoder.cancel(index)
        }

        fun readerStopped() {
            queue.readerStopped().forEach(decoder::cancel)
        }

        fun launch(index: Int, force: Boolean) {
            queue.launch(index, force)
            if (force) decoder.cancel(index)
            decoder.launch(index)
        }

        private suspend fun doInJob(index: Int, force: Boolean, skipHath: Boolean, receiving: () -> Unit) {
            val previousPToken: String?
            val pToken: String
            pTokenLock.withLock {
                if (!force && index in mSpiderDen) {
                    return updatePageState(index, STATE_FINISHED)
                }
                pToken = getPToken(index) ?: return updatePageState(index, STATE_FAILED, PTOKEN_FAILED_MESSAGE)
                previousPToken = getPToken(index - 1)

                mOldDownloadDir?.let { oldDir ->
                    (mOldHashMap?.get(pToken) ?: mOldHashMap?.get(pToken.take(10)))?.let { oldIndex ->
                        if (mSpiderDen.copyFromUniFileToDownloadDir(oldDir, oldIndex, index)) {
                            return updatePageState(index, STATE_FINISHED)
                        }
                    }
                }

                // The lock for delay should be acquired before anything else to maintain FIFO order
                delay(mDownloadDelay - lastRequestTime.elapsedNow())
                lastRequestTime = TimeSource.Monotonic.markNow()
            }
            updatePageState(index, STATE_DOWNLOADING)

            var skipHathKey: String? = null
            var originImageUrl: String? = null
            var error: String? = null
            var forceHtml = false
            runSuspendCatching {
                repeat(2) { retries ->
                    var imageUrl: String? = null
                    var localShowKey: String?

                    showKeyLock.withLock {
                        localShowKey = showKey
                        if (localShowKey == null || forceHtml) {
                            var pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
                            // Skipping H@H costs 50 points, only use it as last resort
                            if (skipHathKey != null) {
                                pageUrl += if ("?" in pageUrl) {
                                    "&nl=$skipHathKey"
                                } else {
                                    "?nl=$skipHathKey"
                                }
                            }
                            EhEngine.getGalleryPage(pageUrl, mSpiderInfo.gid, mSpiderInfo.token)
                                .let { result ->
                                    check509(result.imageUrl)
                                    imageUrl = result.imageUrl
                                    skipHathKey = result.skipHathKey
                                    originImageUrl = result.originImageUrl
                                    localShowKey = result.showKey
                                    showKey = result.showKey
                                }
                        }
                    }

                    if (imageUrl == null) {
                        runSuspendCatching {
                            EhEngine.getGalleryPageApi(
                                mSpiderInfo.gid,
                                index,
                                pToken,
                                localShowKey,
                                previousPToken,
                            )
                        }.getOrElse {
                            forceHtml = true
                            return@repeat
                        }.let {
                            check509(it.imageUrl)
                            imageUrl = it.imageUrl
                            skipHathKey = it.skipHathKey
                            originImageUrl = it.originImageUrl
                        }
                    }

                    if (retries == 0 && skipHath) {
                        forceHtml = true
                        return@repeat
                    }

                    val targetImageUrl: String?
                    val referer: String?

                    if (Settings.getDownloadOriginImage(mSpiderDen.downloadDir != null) && originImageUrl != null) {
                        if (retries == 1 && skipHathKey != null) {
                            originImageUrl += if ("?" in originImageUrl!!) {
                                "&nl=$skipHathKey"
                            } else {
                                "?nl=$skipHathKey"
                            }
                        }
                        val pageUrl = EhUrl.getPageUrl(mSpiderInfo.gid, index, pToken)
                        targetImageUrl = EhEngine.getOriginalImageUrl(originImageUrl!!, pageUrl)
                        referer = EhUrl.referer
                    } else {
                        // Original image url won't change, so only set forceHtml in this case
                        forceHtml = true
                        targetImageUrl = imageUrl
                        referer = null
                    }
                    checkNotNull(targetImageUrl)

                    val attempts = if (retries == 0) 2 else 1
                    for (times in 0 until attempts) {
                        runCatching {
                            Log.d(WORKER_DEBUG_TAG, "Start download image $index attempt #$times")
                            val success = mSpiderDen.makeHttpCallAndSaveImage(
                                index,
                                targetImageUrl,
                                referer,
                                onBody = receiving,
                            ) { contentLength, receivedSize, bytesRead ->
                                notifyPageDownload(index, contentLength, receivedSize, bytesRead)
                            }

                            if (!success) throw EhException(R.string.error_write_failed)
                            Log.d(WORKER_DEBUG_TAG, "Download image $index succeed")
                            updatePageState(index, STATE_FINISHED)
                            return
                        }.exceptionOrNull()?.let { failure ->
                            currentCoroutineContext().ensureActive()
                            ExceptionUtils.throwIfFatal(failure)
                            // An expired URL needs a fresh page, not another identical request.
                            if (failure is StatusCodeException && failure.responseCode in listOf(403, 404, 410) && retries == 0) {
                                forceHtml = true
                                return@repeat
                            }
                            if (times + 1 < attempts && shouldRetryTransfer(failure)) {
                                delay(500L)
                            } else {
                                throw failure
                            }
                        }
                    }
                }
            }.onFailure {
                if (it is QuotaExceededException || it is StatusCodeException && it.responseCode in listOf(429, 509)) {
                    queue.pausePreloads()
                }
                if (it is QuotaExceededException) notifyGet509(index)
                error = ExceptionUtils.getReadableString(it)
            }
            updatePageState(index, STATE_FAILED, error)
        }

        private val decoder = object {
            private val mSemaphore = Semaphore(4)
            private val mDecodeJobMap = hashMapOf<Int, Job>()

            fun cancel(index: Int) {
                synchronized(mDecodeJobMap) {
                    mDecodeJobMap.remove(index)?.cancel()
                }
            }

            fun launch(index: Int) {
                synchronized(mDecodeJobMap) {
                    val currentJob = mDecodeJobMap[index]
                    if (currentJob?.isActive != true) {
                        mDecodeJobMap[index] = launch {
                            doInJob(index)
                        }
                    }
                }
            }

            private suspend fun doInJob(index: Int, recoverMissing: Boolean = true) {
                queue.await(index)
                currentCoroutineContext().ensureActive()
                if (getPageState(index) == STATE_FAILED) return // The fetcher already reported the cause.
                val image = mSemaphore.withPermit {
                    val src = mSpiderDen.getImageSource(index) ?: return@withPermit null
                    Image.decode(src) ?: run {
                        currentCoroutineContext().ensureActive()
                        notifyGetImageFailure(index, DECODE_ERROR)
                        return
                    }
                }
                if (image == null) {
                    // Disk eviction can outlive the FINISHED marker. Recheck storage once.
                    if (!recoverMissing || !queue.recoverMissing(index) { updatePageState(index, STATE_NONE) }) {
                        return notifyGetImageFailure(index, DECODE_ERROR)
                    }
                    return doInJob(index, false)
                }
                runCatching {
                    currentCoroutineContext().ensureActive()
                }.onFailure {
                    image.recycle()
                    throw it
                }
                notifyGetImageSuccess(index, image)
            }
        }
    }

    companion object {
        internal fun shouldRetryTransfer(failure: Throwable): Boolean = when (failure) {
            is SocketException, is SocketTimeoutException,
            is EOFException, is ProtocolException, is UnknownHostException -> true
            is StatusCodeException -> failure.responseCode in listOf(408, 500, 502, 503, 504)
            else -> false
        }

        private val TAG = SpiderQueen::class.java.simpleName
        const val MODE_READ = 0
        const val MODE_DOWNLOAD = 1
        const val STATE_NONE = 0
        const val STATE_DOWNLOADING = 1
        const val STATE_FINISHED = 2
        const val STATE_FAILED = 3
        const val SPIDER_INFO_FILENAME = ".ehviewer"
        const val GET_FULL_HASH = true
        private val sQueenMap = LongSparseArray<SpiderQueen>()
        private val queenLock = Any()
        private val PTOKEN_FAILED_MESSAGE = GetText.getString(R.string.error_get_ptoken_error)
        private val DECODE_ERROR = GetText.getString(R.string.error_decoding_failed)
        private val URL_509_PATTERN = Regex("\\.org/.+/509s?\\.gif")
        private const val WORKER_DEBUG_TAG = "SpiderQueenWorker"

        // A reader opened by gid may reuse an active queen instead of loading the saved progress.
        internal fun acceptsLocalStart(gid: Long, token: String?, page: Int): Boolean {
            val queen = synchronized(queenLock) { sQueenMap[gid] } ?: return true
            return queen.isReady && queen.galleryInfo.token == token && queen.size > 0 &&
                queen.startPage.coerceIn(0, queen.size - 1) == page
        }

        // Called from the detail page. Never fetch previews just to label the Read button.
        suspend fun localStartPage(info: GalleryInfo): Int {
            synchronized(queenLock) { sQueenMap[info.gid] }?.takeIf { it.isReady && it.galleryInfo.token == info.token }?.let { return it.startPage }
            ProgressFiles.await(info.gid)
            return kotlinx.coroutines.withContext(Dispatchers.IO) {
                val saved = SpiderDen.getGalleryDownloadDir(info.gid)?.findFile(SPIDER_INFO_FILENAME)
                    ?.let(::readFromUniFile)?.takeIf { it.gid == info.gid && it.token == info.token }
                    ?: readFromCache(info.gid)?.takeIf { it.token == info.token }
                saved?.startPage?.takeIf { it in 0 until saved.pages } ?: 0
            }
        }

        fun resetStartPage(gid: Long) {
            synchronized(queenLock) { sQueenMap[gid] }?.let {
                it.resetDuringPrepare = true
                if (it.isReady) it.putStartPage(0)
            }
            ProgressFiles.write(gid) {
                SpiderDen.getGalleryDownloadDir(gid)?.findFile(SPIDER_INFO_FILENAME)?.let { file ->
                    readFromUniFile(file)?.takeIf { it.gid == gid }?.let {
                        it.startPage = 0
                        it.saveToUniFile(file)
                    }
                }
                readFromCache(gid)?.takeIf { it.gid == gid }?.let {
                    it.startPage = 0
                    it.saveToCache()
                }
            }
        }

        fun reset(gid: Long) {
            synchronized(queenLock) { sQueenMap[gid] }?.resetStates()
        }

        private fun check509(url: String) {
            if (URL_509_PATTERN in url) throw QuotaExceededException()
        }

        fun obtainSpiderQueen(galleryInfo: GalleryInfo, @Mode mode: Int, localStart: Boolean = false): SpiderQueen {
            val gid = galleryInfo.gid
            // An immediate IO failure must not detach before the constructor publishes the queen.
            return synchronized(queenLock) {
                (sQueenMap[gid] ?: SpiderQueen(galleryInfo, localStart).also { sQueenMap[gid] = it })
                    .also { it.setMode(mode) }
            }.apply {
                launchIO { if (awaitReady()) updateMode() }
            }
        }

        fun releaseSpiderQueen(queen: SpiderQueen, @Mode mode: Int) {
            val unused = synchronized(queenLock) {
                queen.clearMode(mode)
                val last = queen.mReadReference == 0 && queen.mDownloadReference == 0
                val gid = queen.galleryInfo.gid
                if (last && sQueenMap[gid] === queen) sQueenMap.remove(gid)
                last
            }
            queen.run {
                if (unused) stop() else launchIO { if (awaitReady()) updateMode() }
            }
        }

        fun readPreviews(body: String, index: Int, spiderInfo: SpiderInfo) {
            spiderInfo.previewPages = GalleryDetailParser.parsePreviewPages(body)
            val previewSet = GalleryDetailParser.parsePreviewSet(body)
            if (previewSet.size() > 0) {
                if (index == 0) {
                    spiderInfo.previewPerPage = previewSet.size()
                } else {
                    spiderInfo.previewPerPage = previewSet.getPosition(0) / index
                }
            }
            for (i in 0 until previewSet.size()) {
                if (GET_FULL_HASH) {
                    spiderInfo.pTokenMap[previewSet.getPosition(i)] = previewSet.getSha1At(i)
                } else {
                    GalleryPageUrlParser.parse(previewSet.getPageUrlAt(i))?.let {
                        spiderInfo.pTokenMap[it.page] = it.pToken
                    }
                }
            }
        }
    }
}
