package com.hippo.ehviewer.spider

import com.hippo.ehviewer.gallery.ReadingWindow
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Run the production queue on one event loop. Each simulated transfer has two chunks. */
class PageFetchQueueTest {
    private class Fixture(scope: CoroutineScope, slots: Int, smart: Boolean, size: Int = 30) {
        val state = IntArray(size)
        val starts = mutableListOf<Int>()
        val chunks = IntArray(size)
        val gate = CompletableDeferred<Unit>()
        val queue = PageFetchQueue(scope, slots, smart, { size }, state::get, { _, t -> throw t }) { index, _, _, receiving ->
            starts.add(index)
            receiving()
            chunks[index]++
            if (index == starts.first()) gate.await()
            chunks[index]++
            state[index] = SpiderQueen.STATE_FINISHED
        }
        private val window = ReadingWindow()

        suspend fun show(index: Int, count: Int) {
            if (window.first >= 0) queue.cancelRequest(window.first)
            window.move(index, index)
            queue.launch(index)
            val near = window.neighbors(state.size, count)
            val range = near + index
            queue.updateRAList(near, range.min() to range.max())
            yield()
        }

        suspend fun finish(expected: List<Int>) {
            gate.complete(Unit)
            withTimeout(3000) {
                while (expected.any { state[it] != SpiderQueen.STATE_FINISHED }) yield()
            }
            println("starts=$starts counts=${starts.groupingBy { it }.eachCount()} total=${starts.size}")
            assertEquals(expected, starts)
            for (page in expected) assertEquals("chunks of $page", 2, chunks[page])
        }
    }

    @Test fun reverseWhileFirstPageIsBusy() = runBlocking {
        val f = Fixture(this, 1, false)
        f.show(10, 8)
        f.show(9, 8)
        assertEquals(listOf(10), f.starts)
        f.finish(listOf(10, 9, 8, 7, 6, 5, 11, 4, 3))
    }

    @Test fun jumpBackToPartiallyTransferredPreload() = runBlocking {
        val f = Fixture(this, 2, true)
        f.state[10] = SpiderQueen.STATE_FINISHED
        f.show(10, 1)
        assertEquals(1, f.chunks[11])
        f.show(20, 0)
        f.show(11, 0)
        f.finish(listOf(11, 20))
    }

    @Test fun waitingForHeadersYieldsToVisibleEvenWithinWindow() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(30)
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 1, true, { 30 }, state::get, { _, t -> throw t }) { i, _, _, receiving ->
                starts.add(i)
                if (starts.size == 1) awaitCancellation()
                receiving()
                state[i] = SpiderQueen.STATE_FINISHED
            }
            queue.updateRAList(listOf(11), 10 to 11)
            yield()
            queue.launch(9)
            queue.updateRAList(listOf(8, 11), 8 to 11)
            queue.await(9)
            assertEquals(listOf(11, 9), starts.take(2))
            assertEquals(SpiderQueen.STATE_FINISHED, state[9])
            assertEquals(listOf(9), queue.readerStopped())
        }
    }

    @Test fun spareSlotServesNewPageBeforeSlowBodyEnds() = runBlocking {
        val f = Fixture(this, 2, false)
        f.state[10] = SpiderQueen.STATE_FINISHED
        f.show(10, 5)
        assertEquals(listOf(11), f.starts)
        f.show(20, 0)
        assertEquals(SpiderQueen.STATE_FINISHED, f.state[20])
        assertEquals(1, f.chunks[11])
        f.finish(listOf(11, 20))
    }

    @Test fun parallelPreloadReservesVisibleSlotAndSkipsIsolatedFailure() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(10)
            val started = mutableListOf<Int>()
            val gate = CompletableDeferred<Unit>()
            val queue = PageFetchQueue(this, 3, true, { 10 }, state::get, { _, t -> throw t }) { i, _, _, receiving ->
                started.add(i)
                receiving()
                if (i in 1..2) gate.await()
                state[i] = if (i == 1 || i == 4) SpiderQueen.STATE_FAILED else SpiderQueen.STATE_FINISHED
            }
            queue.updateRAList(listOf(1, 2, 3), 0 to 3, parallel = true)
            yield()
            assertEquals(listOf(1, 2), started)
            queue.launch(0)
            queue.await(0)
            assertEquals(listOf(1, 2, 0), started)
            gate.complete(Unit)
            while (state[3] == 0) yield()
            queue.updateRAList(listOf(4, 5), 0 to 5)
            while (state[5] == 0) yield()
            assertEquals(listOf(1, 2, 0, 3, 4, 5), started)
            queue.pausePreloads()
            queue.updateRAList(listOf(6), 0 to 6, parallel = true)
            yield()
            assertTrue(6 !in started)
            queue.launch(7)
            while (state[6] == 0) yield()
            assertEquals(listOf(7, 6), started.takeLast(2))
        }
    }

    @Test fun stoppedReaderDrainsBodiesAndResumesTheSameWindow() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(4)
            val starts = mutableListOf<Int>()
            val gate = CompletableDeferred<Unit>()
            val queue = PageFetchQueue(this, 3, true, { 4 }, state::get, { _, t -> throw t }) { i, _, _, receiving ->
                starts.add(i)
                receiving()
                gate.await()
                state[i] = SpiderQueen.STATE_FINISHED
            }
            queue.updateRAList(listOf(1, 2, 3), 0 to 3, parallel = true)
            yield()
            assertEquals(listOf(1, 2), starts)
            queue.setReaderVisible(false)
            gate.complete(Unit)
            queue.await(1)
            queue.await(2)
            yield()
            assertEquals(listOf(1, 2), starts)
            assertTrue((1..2).all { state[it] == SpiderQueen.STATE_FINISHED })
            queue.setReaderVisible(true)
            queue.await(3)
            assertEquals(listOf(1, 2, 3), starts)
        }
    }

    @Test fun policyAfterSlowMissDoesNotLoseForegroundPromotionOrSpin() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(4)
            val starts = mutableListOf<Int>()
            val gate = CompletableDeferred<Unit>()
            var budget = Int.MAX_VALUE
            var probes = 0
            val queue = PageFetchQueue(this, 3, true, { 4 }, state::get, { _, t -> throw t },
                completeLocal = { probes++; gate.await(); false },
                preloadLimit = { budget },
            ) { i, _, _, _ ->
                starts.add(i)
                state[i] = SpiderQueen.STATE_FINISHED
            }
            queue.updateRAList(listOf(1, 2), 0 to 2, parallel = true)
            yield()
            assertEquals(2, probes)
            budget = 0
            queue.launch(2)
            gate.complete(Unit)
            queue.await(1)
            queue.await(2)
            yield()
            assertEquals(listOf(2), starts)
            assertEquals(0, state[1])
            assertTrue(probes <= 3) // At most one more check when the visible page finishes.
            queue.launch(1)
            queue.await(1)
            assertEquals(listOf(2, 1), starts)
        }
    }

    @Test fun meteredLimitAppliesBeforeFilteringCachedNeighbors() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(4)
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 3, true, { 4 }, state::get, { _, t -> throw t },
                preloadLimit = { 1 },
            ) { i, _, _, _ ->
                starts.add(i)
                state[i] = SpiderQueen.STATE_FINISHED
            }
            queue.updateRAList(listOf(2, 3), 0 to 3, parallel = true, nearest = 1)
            queue.await(2)
            queue.await(3)
            assertTrue(starts.isEmpty())
            queue.updateRAList(listOf(2, 3), 1 to 3, parallel = true)
            queue.await(2)
            queue.await(3)
            assertEquals(listOf(2), starts)
            queue.setReaderVisible(false)
            queue.enterDownloadMode()
            for (i in state.indices) queue.await(i)
            assertEquals(listOf(0, 1, 2, 3), starts.sorted())
        }
    }

    @Test fun localPageBypassesBusyTransferButForcedReloadWaits() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(3)
            val gate = CompletableDeferred<Unit>()
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 1, true, { 3 }, state::get, { _, t -> throw t },
                completeLocal = { index ->
                    if (index == 1) {
                        state[index] = SpiderQueen.STATE_FINISHED
                        true
                    } else false
                },
            ) { index, _, _, receiving ->
                starts.add(index)
                receiving()
                if (index == 0) gate.await()
                state[index] = SpiderQueen.STATE_FINISHED
            }
            queue.launch(0)
            yield()
            queue.launch(1)
            queue.await(1)
            assertEquals(SpiderQueen.STATE_FINISHED, state[1])
            assertEquals(listOf(0), starts)
            queue.launch(1, force = true)
            yield()
            assertEquals(listOf(0), starts)
            gate.complete(Unit)
            queue.await(1)
            assertEquals(listOf(0, 1), starts)
        }
    }

    @Test fun forcedReloadCancelsInFlightLocalProbe() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(1)
            val probeStarted = CompletableDeferred<Unit>()
            val gate = CompletableDeferred<Unit>()
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 1, true, { 1 }, state::get, { _, t -> throw t },
                completeLocal = { index ->
                    probeStarted.complete(Unit)
                    gate.await()
                    state[index] = SpiderQueen.STATE_FINISHED
                    true
                },
            ) { index, _, _, receiving ->
                starts.add(index)
                receiving()
                state[index] = SpiderQueen.STATE_FINISHED
            }
            queue.launch(0)
            probeStarted.await()
            queue.launch(0, force = true)
            queue.await(0)
            assertEquals(listOf(0), starts)
            assertEquals(SpiderQueen.STATE_FINISHED, state[0])
            assertTrue(!gate.isCompleted)
        }
    }

    @Test fun localMissFallsBackToFetch() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(1)
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 1, true, { 1 }, state::get, { _, t -> throw t },
                completeLocal = { false },
            ) { index, _, _, receiving ->
                starts.add(index)
                receiving()
                state[index] = SpiderQueen.STATE_FINISHED
            }
            queue.launch(0)
            queue.await(0)
            assertEquals(listOf(0), starts)
            assertEquals(SpiderQueen.STATE_FINISHED, state[0])
        }
    }

    private suspend fun checkCompletedAcrossModeSwitch(resetState: Int, useLocal: Boolean) {
        withTimeout(3000) {
            val stateLock = Any()
            val state = IntArray(3)
            val probeSet = CompletableDeferred<Unit>()
            val releaseProbe = CompletableDeferred<Unit>()
            val starts = java.util.Collections.synchronizedList(mutableListOf<Int>())
            val worker = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            try {
                val queue = PageFetchQueue(worker, 2, true, { 3 },
                    { i -> synchronized(stateLock) { state[i] } }, { _, t -> throw t },
                    completeLocal = { i ->
                        if (useLocal && i == 0 && !probeSet.isCompleted) {
                            synchronized(stateLock) { state[0] = SpiderQueen.STATE_FINISHED }
                            probeSet.complete(Unit)
                            releaseProbe.await()
                            true
                        } else false
                    },
                ) { i, _, _, receiving ->
                    starts.add(i)
                    receiving()
                    synchronized(stateLock) { state[i] = SpiderQueen.STATE_FINISHED }
                    if (!useLocal && i == 0 && !probeSet.isCompleted) {
                        probeSet.complete(Unit)
                        releaseProbe.await()
                    }
                }
                queue.updateRAList(listOf(0), 0 to 0)
                probeSet.await()
                queue.updateRAList(emptyList(), 0 to 0) // page 0 remains active, but is no longer nearby
                val field = queue.javaClass.getDeclaredField("mFetcherJobMap").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val jobs = field.get(queue) as MutableMap<Int, kotlinx.coroutines.Job>
                synchronized(jobs) {
                    val active = checkNotNull(jobs[0])
                    releaseProbe.complete(Unit)
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
                    while (!active.isCompleted && System.nanoTime() < deadline) Thread.yield()
                    check(active.isCompleted) { "local job did not finish before its completion handler" }
                    synchronized(stateLock) { state[0] = resetState }
                    queue.enterDownloadMode()
                    assertTrue("original page still occupies the fetcher map", jobs[0] === active)
                    val bookField = queue.javaClass.getDeclaredField("book").apply { isAccessible = true }
                    val book = checkNotNull(bookField.get(queue))
                    val cursorField = book.javaClass.getDeclaredField("cursor").apply { isAccessible = true }
                    assertEquals("cursor skipped the active page 0", 2, cursorField.getInt(book))
                }
                while (synchronized(jobs) { jobs.isNotEmpty() }) yield()
                assertEquals(SpiderQueen.STATE_FINISHED, synchronized(stateLock) { state[1] })
                assertEquals(SpiderQueen.STATE_FINISHED, synchronized(stateLock) { state[2] })
                val expectedState = if (resetState == 0) SpiderQueen.STATE_FINISHED else resetState
                assertEquals("page 0 final state", expectedState, synchronized(stateLock) { state[0] })
                val expectedZeroStarts = (if (useLocal) 0 else 1) + (if (resetState == 0) 1 else 0)
                assertEquals(listOf(2, 1) + List(expectedZeroStarts) { 0 }, starts.sortedDescending())
                assertEquals(expectedZeroStarts, starts.count { it == 0 })
                queue.exitDownloadMode()
            } finally {
                worker.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
    }

    @Test fun completedLocalProbeResetDuringModeSwitchIsRevisited() = runBlocking {
        checkCompletedAcrossModeSwitch(0, useLocal = true)
        checkCompletedAcrossModeSwitch(0, useLocal = false)
    }

    @Test fun completedOrFailedPageIsNotFetchedAgainAfterSwitch() = runBlocking {
        for (local in listOf(true, false)) {
            checkCompletedAcrossModeSwitch(SpiderQueen.STATE_FINISHED, useLocal = local)
            checkCompletedAcrossModeSwitch(SpiderQueen.STATE_FAILED, useLocal = local)
        }
    }

    @Test fun unfinishedJobInCurrentWindowDoesNotLoop() = runBlocking {
        withTimeout(3000) {
            val starts = mutableListOf<Int>()
            val queue = PageFetchQueue(this, 1, true, { 1 }, { 0 }, { _, t -> throw t }) { index, _, _, _ ->
                starts.add(index) // deliberately violates the fetch state contract
            }
            val field = queue.javaClass.getDeclaredField("mFetcherJobMap").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val jobs = field.get(queue) as MutableMap<Int, kotlinx.coroutines.Job>
            queue.enterDownloadMode()
            while (synchronized(jobs) { jobs.isNotEmpty() }) yield()
            assertEquals(listOf(0), starts)
            queue.exitDownloadMode()
        }
    }

    @Test fun completionFromPreviousDownloadWindowIsRevisited() = runBlocking {
        withTimeout(3000) {
            val stateLock = Any()
            val state = IntArray(3)
            val started = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            val starts = java.util.Collections.synchronizedList(mutableListOf<Int>())
            val worker = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Default)
            try {
                val queue = PageFetchQueue(worker, 2, true, { 3 },
                    { i -> synchronized(stateLock) { state[i] } }, { _, t -> throw t },
                    completeLocal = { i ->
                        if (i == 0 && !started.isCompleted) {
                            synchronized(stateLock) { state[0] = SpiderQueen.STATE_FINISHED }
                            started.complete(Unit)
                            release.await()
                            true
                        } else false
                    },
                ) { i, _, _, receiving ->
                    starts.add(i)
                    receiving()
                    synchronized(stateLock) { state[i] = SpiderQueen.STATE_FINISHED }
                }
                val field = queue.javaClass.getDeclaredField("mFetcherJobMap").apply { isAccessible = true }
                @Suppress("UNCHECKED_CAST")
                val jobs = field.get(queue) as MutableMap<Int, kotlinx.coroutines.Job>
                queue.enterDownloadMode()
                started.await()
                queue.launch(0) // preserve the in-flight task when the first window exits
                queue.exitDownloadMode()
                while (synchronized(jobs) { jobs.keys.any { it != 0 } }) yield()
                synchronized(jobs) {
                    val old = checkNotNull(jobs[0])
                    release.complete(Unit)
                    val deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(2)
                    while (!old.isCompleted && System.nanoTime() < deadline) Thread.yield()
                    check(old.isCompleted)
                    synchronized(stateLock) { state[0] = 0 }
                    queue.enterDownloadMode()
                    assertTrue(jobs[0] === old)
                }
                while (synchronized(jobs) { jobs.isNotEmpty() }) yield()
                assertTrue(synchronized(stateLock) { state.all { it == SpiderQueen.STATE_FINISHED } })
                assertEquals(1, starts.count { it == 0 })
                queue.exitDownloadMode()
            } finally {
                worker.coroutineContext[kotlinx.coroutines.Job]?.cancel()
            }
        }
    }

    @Test fun cancelledJobIsStillRevisitedInCurrentDownloadWindow() = runBlocking {
        withTimeout(3000) {
            val state = IntArray(1)
            val starts = mutableListOf<Int>()
            val began = CompletableDeferred<Unit>()
            val queue = PageFetchQueue(this, 1, true, { 1 }, state::get, { _, t -> throw t }) { index, _, _, _ ->
                starts.add(index)
                if (starts.size == 1) {
                    began.complete(Unit)
                    awaitCancellation()
                }
                state[index] = SpiderQueen.STATE_FINISHED
            }
            val field = queue.javaClass.getDeclaredField("mFetcherJobMap").apply { isAccessible = true }
            @Suppress("UNCHECKED_CAST")
            val jobs = field.get(queue) as MutableMap<Int, kotlinx.coroutines.Job>
            queue.enterDownloadMode()
            began.await()
            synchronized(jobs) { checkNotNull(jobs[0]).cancel() }
            while (synchronized(jobs) { jobs.isNotEmpty() }) yield()
            assertEquals(SpiderQueen.STATE_FINISHED, state[0])
            assertEquals(listOf(0, 0), starts)
            queue.exitDownloadMode()
        }
    }

    @Test fun jumpsDuringBookDownload() = runBlocking {
        val f = Fixture(this, 1, true, size = 8)
        f.queue.enterDownloadMode()
        yield()
        for (page in listOf(4, 7, 6)) f.show(page, 3)
        assertEquals(listOf(0), f.starts)
        f.finish(listOf(0, 6, 5, 4, 7, 1, 2, 3))
        assertTrue(f.state.all { it == SpiderQueen.STATE_FINISHED })
    }
}
