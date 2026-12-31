package com.hippo.glgallery

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.ui.SettingsActivity
import com.hippo.glview.image.GLImageMovableTextView
import com.hippo.glview.view.GLRoot
import com.hippo.glview.view.GLRootView
import com.hippo.glview.view.GLView
import com.hippo.glview.widget.GLProgressView
import com.hippo.image.Image
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.*
import org.junit.Test

/** Record real controls immediately after GalleryView.render draws them, before the next GL idle. */
class PageFeedbackTest {
    private val grace = GalleryPageView.FEEDBACK_DELAY_MS
    private val text = GLImageMovableTextView::class.java.getDeclaredField("mText").apply { isAccessible = true }
    private val frames = CopyOnWriteArrayList<Frame>()
    private val provider = Pages()
    private lateinit var root: Root
    private lateinit var gallery: GalleryView
    private val start = SystemClock.uptimeMillis()

    private data class Frame(val ms: Long, val index: Int, val state: String, val view: Int, val requests: Int)

    private class Root(context: Context) : GLRootView(context) {
        // Hold selected callbacks across a real unbind/rebind or forced retry.
        private val held = mutableListOf<GLRoot.OnGLIdleListener>()
        private var holding: Thread? = null
        override fun addOnGLIdleListener(listener: GLRoot.OnGLIdleListener) {
            if (holding === Thread.currentThread()) held.add(listener) else super.addOnGLIdleListener(listener)
        }
        fun hold(send: () -> Unit) {
            holding = Thread.currentThread()
            try { send() } finally { holding = null }
        }
        fun releaseHeld() {
            check(held.isNotEmpty())
            held.forEach(::addOnGLIdleListener)
            held.clear()
        }
    }

    private class Pages : GalleryProvider() {
        override val size = 12
        override val isReady = true
        override fun start() = Unit
        override suspend fun awaitReady() = true
        val calls = CopyOnWriteArrayList<Int>()
        private val pending = mutableSetOf<Int>()
        override fun bindPage(index: Int) {
            if (isCached(index)) request(index) else pending.add(index)
        }
        override fun onViewport(first: Int, last: Int) {
            for (i in first..last) if (pending.remove(i)) request(i)
        }
        override fun onCancelRequest(index: Int) { pending.remove(index) }
        override fun onForceRequest(index: Int) { calls.add(index) }
        override fun onRequest(index: Int) {
            calls.add(index)
            when (index) {
                1 -> {
                    notifyPagePercent(index, .4f)
                    notifyPagePercent(index, 1f)
                    finish(index)
                }
                2 -> notifyPagePercent(index, .37f)
                3 -> notifyPageFailed(index, "Retry")
                5 -> notifyPagePercent(index, 1f)
            }
        }
        fun finish(index: Int) {
            val bitmap = Bitmap.createBitmap(80, 120, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff33aa66.toInt())
            notifyPageSucceed(index, Image.create(bitmap))
        }
    }

    private fun record(first: Int, last: Int) {
        for (i in first..last) {
            val page = gallery.findPageByIndex(i) ?: continue
            val info = page.getComponent(1)
            val progress = info.getComponent(2) as GLProgressView
            val state = when {
                // A visible label inside a hidden page is skipped by GLView.renderChild.
                page.visibility != GLView.VISIBLE -> "hidden"
                info.visibility == GLView.VISIBLE -> {
                    val label = text.get(info.getComponent(0))
                    when {
                        page.isError && progress.visibility == GLView.GONE -> "error:$label"
                        progress.visibility != GLView.VISIBLE -> "label:$label"
                        progress.isIndeterminate -> "spinner:$label"
                        else -> "progress:$label"
                    }
                }
                page.isLoaded && page.imageView.isLoaded -> "image"
                else -> "blank"
            }
            frames.add(Frame(SystemClock.uptimeMillis() - start, i, state, System.identityHashCode(page), provider.calls.count { it == i }))
        }
    }

    private fun runReader(name: String, test: () -> Unit) {
        provider.finish(0) // Populate the real memory cache, without a listener or a worker request.
        ActivityScenario.launch(SettingsActivity::class.java).use { host ->
            host.onActivity { activity ->
                root = Root(activity)
                val adapter = object : SimpleAdapter(root, provider) {
                    override fun onViewport(first: Int, last: Int) {
                        record(first, last)
                        super.onViewport(first, last)
                    }
                }
                val listener = object : GalleryView.Listener {
                    override fun onTapErrorText(index: Int) = provider.forceRequest(index)
                    override fun onUpdateCurrentIndex(index: Int, endIndex: Int) = Unit
                    override fun onTapMenuArea() = Unit
                    override fun onTapSliderArea() = Unit
                    override fun onLongPressPage(index: Int) = Unit
                }
                gallery = GalleryView.Builder(activity, adapter).setListener(listener).build()
                provider.setListener(adapter)
                provider.setGLRoot(root)
                root.setContentPane(gallery)
                activity.addContentView(root, ViewGroup.LayoutParams(480, 720))
            }
            try {
                await(0, "image")
                assertEquals("image", frames.first().state)
                test()
                assertFalse(frames.any { "100%" in it.state })
            } finally {
                host.onActivity {
                    root.lockRenderThread()
                    try {
                        provider.setListener(null)
                        root.setContentPane(null)
                        provider.stop()
                    } finally { root.unlockRenderThread() }
                }
                File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "feedback-$name.log")
                    .writeText("graceMs=$grace calls=${provider.calls}\n" + frames.joinToString("\n", postfix = "\n"))
            }
        }
    }

    private fun await(index: Int, state: String, from: Int = 0): Frame {
        repeat(400) {
            frames.drop(from).firstOrNull { it.index == index && it.state == state }?.let { return it }
            Thread.sleep(10)
        }
        error("Missing $index $state after $from; latest: ${frames.takeLast(5)}")
    }

    @Test fun cancelledDeliveryReleasesWithoutAnotherFrame() = runReader("pressure") {
        val index = 10
        val image = Image.create(Bitmap.createBitmap(200, 320, Bitmap.Config.ARGB_8888))
        root.hold {
            provider.request(index)
            provider.notifyPageSucceed(index, image)
            provider.trimMemory()
            assertFalse(image.isRecycled)
            provider.cancelRequest(index)
            assertTrue(image.isRecycled)
        }
        root.releaseHeld()
        val cached = Image.create(Bitmap.createBitmap(200, 320, Bitmap.Config.ARGB_8888))
        root.hold {
            provider.notifyPageSucceed(index, cached)
            provider.request(index)
            provider.trimMemory()
            assertFalse(cached.isRecycled)
            provider.stop()
            assertTrue(cached.isRecycled)
        }
        root.releaseHeld()
    }

    @Test fun cachePreloadAndSlowDecode() = runReader("transfer") {
        assertTrue(provider.calls.isEmpty())
        provider.notifyPagePercent(1, 1f) // Already bound offscreen, like a finished disk preload.
        Thread.sleep(grace + 40)
        gallery.setCurrentPage(1)
        val image = await(1, "image")
        assertTrue(image.ms - frames.first { it.index == 1 }.ms < grace)
        provider.notifyPagePercent(1, .9f)
        provider.notifyPageFailed(1, "late")
        Thread.sleep(grace + 40)
        val afterLate = frames.size
        root.requestRender()
        await(1, "image", afterLate)
        assertTrue(frames.all { it.state in listOf("blank", "image") })
        assertTrue(frames.dropWhile { it != image }.all { it.state == "image" })

        gallery.setCurrentPage(2)
        val percent = await(2, "progress:3 · 37%")
        assertTrue(percent.ms - frames.first { it.index == 2 }.ms >= grace)
        provider.notifyPagePercent(2, 1f)
        await(2, "spinner:3")
        provider.notifyPagePercent(2, .7f)
        Thread.sleep(grace)
        provider.finish(2)
        await(2, "image")
        assertFalse(frames.any { "70%" in it.state })
        gallery.setCurrentPage(5)
        await(5, "spinner:6")
        provider.finish(5)
        await(5, "image")
        val returnFrom = frames.size
        gallery.setCurrentPage(1)
        await(1, "image", returnFrom)
        assertEquals("image", frames.drop(returnFrom).first { it.index == 1 }.state)
        assertEquals(listOf(1, 2, 5), provider.calls)
    }

    @Test fun errorTapAndSilentRetry() = runReader("retry") {
        gallery.setCurrentPage(3)
        val error = await(3, "error:4")
        assertTrue(error.ms - frames.first { it.index == 3 }.ms < grace)
        root.hold {
            provider.notifyPagePercent(3, .8f)
            provider.notifyPageFailed(3, "old")
            provider.finish(3)
        }
        val beforeTap = frames.size
        gallery.onSingleTapConfirmed(240f, 360f)
        val retry = await(3, "blank", beforeTap)
        root.releaseHeld()
        val waiting = await(3, "spinner:4")
        assertTrue(waiting.ms - retry.ms >= grace - 70) // first retry frame follows the GL callback
        provider.finish(3)
        await(3, "image")
        assertEquals(listOf(3, 3), provider.calls)
    }

    @Test fun slowHalfKeepsFeedbackAfterPartnerLoads() = runReader("paired") {
        gallery.setDoublePageEnabled(true)
        for ((fast, slow) in listOf(6 to 7, 11 to 10)) {
            val start = frames.size
            gallery.setCurrentPage(minOf(fast, slow))
            await(fast, "spinner:${fast + 1}", start)
            await(slow, "spinner:${slow + 1}", start)
            provider.finish(fast)
            await(fast, "image", start)
            val paired = frames.size
            provider.notifyPagePercent(slow, .37f)
            await(slow, "progress:${slow + 1} · 37%", paired)
            val decoding = frames.size
            provider.notifyPagePercent(slow, 1f)
            await(slow, "spinner:${slow + 1}", decoding)
            provider.finish(slow)
            await(slow, "image", decoding)
        }
    }

    @Test fun silentWaitRebindAndMultipleVisiblePages() = runReader("reuse") {
        gallery.setCurrentPage(4)
        await(4, "blank")
        root.hold { provider.notifyPageFailed(4, "unbound") }
        gallery.setCurrentPage(8)
        await(8, "blank")
        val from = frames.size
        gallery.setCurrentPage(4)
        await(4, "blank", from)
        root.releaseHeld()
        val silent = await(4, "spinner:5", from)
        assertTrue(silent.ms - frames.drop(from).first { it.index == 4 }.ms >= grace)
        assertEquals(2, silent.requests)
        // Pool order isn't fixed. Verify at least one actual visible cross-index reuse.
        assertTrue(frames.groupBy { it.view }.values.any { history -> history.distinctBy { it.index }.size > 1 })
        gallery.setDoublePageEnabled(true)
        gallery.setCurrentPage(6)
        await(6, "spinner:7")
        await(7, "spinner:8")
        gallery.layoutMode = GalleryView.LAYOUT_TOP_TO_BOTTOM
        gallery.setCurrentPage(8)
        await(8, "spinner:9")
        await(9, "spinner:10")
        assertFalse(frames.any { it.state.startsWith("error") })
    }
}
