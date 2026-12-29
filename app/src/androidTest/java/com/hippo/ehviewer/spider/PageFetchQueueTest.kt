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
