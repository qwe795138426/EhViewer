package com.hippo.ehviewer.spider

import android.graphics.Bitmap
import android.util.Log
import androidx.preference.PreferenceManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.data.BaseGalleryInfo
import com.hippo.ehviewer.gallery.EhGalleryProvider
import com.hippo.unifile.UniFile
import java.io.File
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadWindowTest {
    @Test fun visibleAndReverseNeighborsWinWithoutSkippingTheBook() {
        val window = DownloadWindow(1000, 2)
        val active = mutableSetOf<Int>()
        val done = mutableSetOf<Int>()
        fun next() = window.next(active, listOf(711, 712), listOf(710, 709, 713), done::contains)
        assertEquals(711, next())
        active.add(711)
        assertEquals(712, next())
        active.add(712)
        assertNull(next())
        done.addAll(active)
        active.clear()
        val order = generateSequence { next()?.also { assertTrue(done.add(it)) } }.toList()
        assertEquals(listOf(710, 709, 713, 0, 1), order.take(5))
        assertEquals(1000, done.size)
        done.remove(15)
        window.revisit(15)
        assertEquals(15, next())
    }

    @Test fun rapidJumpAndStopWithSaturatedWorkers() = runBlocking {
        val inst = InstrumentationRegistry.getInstrumentation()
        val prefs = PreferenceManager.getDefaultSharedPreferences(inst.targetContext)
        val saved = prefs.all
        try {
            for (smart in listOf(false, true)) {
                prefs.edit().putBoolean("smart_preload", smart)
                    .putString(Settings.KEY_PRELOAD_IMAGE, "1")
                    .putString(Settings.KEY_MULTI_THREAD_DOWNLOAD, "2").apply()
                checkSaturatedWorkers(inst.targetContext.cacheDir, smart)
            }
        } finally {
            val restore = prefs.edit()
            for (key in listOf("smart_preload", Settings.KEY_PRELOAD_IMAGE, Settings.KEY_MULTI_THREAD_DOWNLOAD)) {
                when (val value = saved[key]) {
                    null -> restore.remove(key)
                    is Boolean -> restore.putBoolean(key, value)
                    is String -> restore.putString(key, value)
                }
            }
            // Instrumentation may terminate the process as soon as the test returns.
            check(restore.commit())
        }
    }

    private suspend fun checkSaturatedWorkers(cacheDir: File, smart: Boolean) {
        val dir = File(cacheDir, "test-book-${System.nanoTime()}")
        check(dir.mkdir())
        val info = BaseGalleryInfo(gid = -System.nanoTime(), token = "test", pages = 80)
        val image = Bitmap.createBitmap(40, 60, Bitmap.Config.ARGB_8888)
        repeat(info.pages) { i ->
            File(dir, SpiderDen.perFilename(i, ".png")).outputStream().use {
                image.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        image.recycle()
        SpiderInfo(info.gid, info.token, info.pages).saveToCache().getOrThrow()
        val reader = EhGalleryProvider(info)
        reader.start()
        val queen = SpiderQueen.obtainSpiderQueen(info, SpiderQueen.MODE_READ)
        var downloading = false
        try {
            assertTrue(reader.awaitReady())
            queen.mSpiderDen.downloadDir = UniFile.fromFile(dir)
            val worker = queen.field("mWorkerScope").field("queue")
            val lock = worker.field("mFetcherJobMap") as Map<*, *>
            fun queued() = synchronized(lock) { lock.keys.toSet() }
            val permits = worker.field("mSemaphore") as Semaphore
            val slots = permits.availablePermits
            assertEquals(2, slots)
            repeat(slots) { permits.acquire() }
            try {
                SpiderQueen.obtainSpiderQueen(info, SpiderQueen.MODE_DOWNLOAD)
                downloading = true
                withTimeout(3000) { while (queued().size != slots) delay(10) }
                for (index in listOf(40, 55, 70, 60)) {
                    reader.bindPage(index)
                    reader.onViewport(index, index)
                }
                withTimeout(3000) { while (queued().size > slots + 1) delay(10) }
                assertTrue(60 in queued())
                assertFalse(40 in queued() || 55 in queued() || 70 in queued())
                SpiderQueen.releaseSpiderQueen(queen, SpiderQueen.MODE_DOWNLOAD)
                downloading = false
                // Smart preload waits for the visible page; normal preload refills the
                // spare slot in the latest reading direction even after the book stops.
                val expected = if (smart) setOf(60) else setOf(60, 59)
                withTimeout(3000) { while (queued() != expected) delay(10) }
                Log.i("DownloadWindowTest", "smart=$smart after stop: ${queued()}")
            } finally {
                repeat(slots) { permits.release() }
            }
            withTimeout(3000) { while (queen.mPageStateArray[60] != SpiderQueen.STATE_FINISHED) delay(10) }
            SpiderQueen.obtainSpiderQueen(info, SpiderQueen.MODE_DOWNLOAD)
            downloading = true
            withTimeout(5000) { while (queen.mPageStateArray.any { it != SpiderQueen.STATE_FINISHED }) delay(10) }
        } finally {
            if (downloading) SpiderQueen.releaseSpiderQueen(queen, SpiderQueen.MODE_DOWNLOAD)
            reader.stop()
            SpiderQueen.releaseSpiderQueen(queen, SpiderQueen.MODE_READ)
            dir.deleteRecursively()
        }
    }

    private fun Any.field(name: String): Any = javaClass.getDeclaredField(name).apply { isAccessible = true }.get(this)!!
}
