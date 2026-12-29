package com.hippo.glgallery

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import android.widget.SeekBar
import com.google.android.material.materialswitch.MaterialSwitch
import android.widget.TextView
import com.hippo.ehviewer.setTestLocales
import com.hippo.ehviewer.testLocales
import androidx.core.content.FileProvider
import androidx.core.os.LocaleListCompat
import androidx.core.view.descendants
import androidx.preference.PreferenceManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.ChipGroup
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.ui.GalleryActivity
import com.hippo.glview.view.GLRootView
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class OneHandTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private lateinit var activity: GalleryActivity
    private val root get() = activity.findViewById<GLRootView>(R.id.gl_root_view)
    private val galleryField = GalleryActivity::class.java.getDeclaredField("mGalleryView").apply { isAccessible = true }
    // An idle main queue doesn't imply a newly shown dialog already owns window focus.
    private fun withOptions(block: (ViewGroup) -> Unit) {
        repeat(60) {
            var found = false
            inst.runOnMainSync {
                val dialog = WindowInspector.getGlobalWindowViews().singleOrNull {
                    it.hasWindowFocus() && it.findViewById<View>(R.id.reading_direction)?.isShown == true &&
                        it.findViewById<View>(android.R.id.button2)?.isShown == true
                } as? ViewGroup ?: return@runOnMainSync
                block(dialog)
                found = true
            }
            if (found) return
            Thread.sleep(50)
        }
        error("Reader options did not acquire focus")
    }

    private fun awaitPage(index: Int): Float {
        var scale = 0f
        var page = -1
        repeat(100) {
            inst.runOnMainSync {
                val bar = activity.findViewById<SeekBar>(R.id.seek_bar)
                page = bar.progress
                if (page == index && bar.max == 6) {
                    val gl = root
                    gl.lockRenderThread()
                    try {
                        val view = galleryField.get(activity) as? GalleryView
                        val image = view?.findPageByIndex(index)?.imageView
                        if (image?.isLoaded == true) scale = image.scale
                    } finally { gl.unlockRenderThread() }
                }
            }
            if (scale > 0f) return scale
            Thread.sleep(40)
        }
        error("Expected loaded page $index, current=$page")
    }

    private fun tap(x: Float, y: Float, twice: Boolean = false) {
        repeat(if (twice) 2 else 1) {
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                inst.runOnMainSync {
                    val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, root.width * x, root.height * y, 0)
                    try { root.dispatchTouchEvent(event) } finally { event.recycle() }
                }
                Thread.sleep(if (twice && action == MotionEvent.ACTION_UP) 100 else 40)
            }
        }
        Thread.sleep(580)
        inst.waitForIdleSync()
    }

    private fun options(enabled: Boolean, direction: Int, cancel: Boolean = false, screenshot: String? = null) {
        tap(.5f, .24f)
        withOptions { dialog ->
            val title = activity.getString(R.string.reader_tools)
            assertTrue(dialog.descendants.filterIsInstance<TextView>().any { it.text == title && it.isShown })
            val toggle = dialog.findViewById<MaterialSwitch>(R.id.one_hand_taps)
            assertEquals(Settings.oneHandTaps, toggle.isChecked)
            assertEquals(Settings.readingDirection != GalleryView.LAYOUT_TOP_TO_BOTTOM, toggle.isShown)
            dialog.findViewById<ChipGroup>(R.id.reading_direction).getChildAt(direction).performClick()
            assertEquals(direction != GalleryView.LAYOUT_TOP_TO_BOTTOM, toggle.isShown)
            if (toggle.isShown) {
                assertEquals(activity.getString(R.string.reader_one_hand_taps), toggle.text.toString())
                if (toggle.isChecked != enabled) toggle.performClick()
                assertEquals(enabled, toggle.isChecked)
            }
        }
        Thread.sleep(300)
        if (screenshot != null) {
            withOptions { dialog ->
                val toggle = dialog.findViewById<MaterialSwitch>(R.id.one_hand_taps)
                val bounds = Rect()
                check(toggle.getGlobalVisibleRect(bounds))
                val min = 48 * toggle.resources.displayMetrics.density
                check(bounds.height() >= min && bounds.width() >= min && toggle.isClickable)
                check(toggle.layout.getEllipsisCount(toggle.lineCount - 1) == 0)
                Log.i("OneHand", "$screenshot toggle=$bounds lines=${toggle.lineCount} checked=${toggle.isChecked}")
            }
            val shot = inst.uiAutomation.takeScreenshot()
            File(ctx.cacheDir, "one-hand-$screenshot.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
            shot.recycle()
        }
        withOptions { dialog ->
            val id = if (cancel) android.R.id.button2 else android.R.id.button1
            check(dialog.findViewById<View>(id).performClick())
        }
        Thread.sleep(400)
    }

    @Test fun dragToPinch() = exercise("zh-CN", true, gestures = true)

    private fun gestures() {
        val automation = inst.uiAutomation
        val origin = IntArray(2)
        inst.runOnMainSync { root.getLocationOnScreen(origin) }
        val width = root.width
        val height = root.height
        var down = 0L
        fun send(action: Int, x: Float, y: Float, x2: Float? = null) {
            val time = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) down = time
            val count = if (x2 == null) 1 else 2
            val ids = Array(count) { MotionEvent.PointerProperties().apply { id = it; toolType = MotionEvent.TOOL_TYPE_FINGER } }
            val points = Array(count) { MotionEvent.PointerCoords().apply {
                this.x = origin[0] + width * (if (it == 0) x else x2!!)
                this.y = origin[1] + height * y
                pressure = 1f
                size = .1f
            } }
            val event = MotionEvent.obtain(down, time, action, count, ids, points, 0, 0, 1f, 1f,
                0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0)
            try { check(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            Thread.sleep(22)
        }
        fun state(label: String, index: Int = 1, slider: Boolean = false): Pair<Float, Int> {
            Thread.sleep(500)
            val scale = awaitPage(index)
            var offset = 0
            inst.runOnMainSync {
                root.lockRenderThread()
                try {
                    val page = (galleryField.get(activity) as GalleryView).findPageByIndex(index)!!
                    offset = page.imageView.maxDx
                } finally { root.unlockRenderThread() }
                assertTrue(activity.hasWindowFocus())
                assertEquals(slider, activity.findViewById<View>(R.id.seek_bar_panel).isShown)
            }
            Log.i("ReaderTouch", "$label page=$index scale=$scale x=$offset slider=$slider")
            return scale to offset
        }
        fun touch(x: Float, y: Float, twice: Boolean = false) {
            repeat(if (twice) 2 else 1) {
                if (it > 0) Thread.sleep(75)
                send(MotionEvent.ACTION_DOWN, x, y)
                send(MotionEvent.ACTION_UP, x, y)
            }
        }
        touch(.85f, .75f)
        val fit = state("single")
        send(MotionEvent.ACTION_DOWN, .39f, .56f)
        send(MotionEvent.ACTION_MOVE, .39f, .50f)
        send(MotionEvent.ACTION_POINTER_DOWN or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), .39f, .5f, .61f)
        for (x in listOf(.34f, .29f, .24f, .19f, .14f)) send(MotionEvent.ACTION_MOVE, x, .5f, 1f - x)
        send(MotionEvent.ACTION_POINTER_UP or (1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT), .14f, .5f, .86f)
        send(MotionEvent.ACTION_UP, .14f, .5f)
        val zoom = state("drag-then-pinch")
        assertTrue("pinch $fit -> $zoom", zoom.first > fit.first * 1.2f && zoom.second > 0)
        send(MotionEvent.ACTION_DOWN, .60f, .5f)
        for (x in listOf(.56f, .52f, .48f, .44f)) send(MotionEvent.ACTION_MOVE, x, .5f)
        Thread.sleep(180)
        send(MotionEvent.ACTION_UP, .44f, .5f)
        val drag = state("pan")
        assertEquals(zoom.first, drag.first, .001f)
        assertTrue(drag.second > zoom.second + width / 12)
        inst.runOnMainSync {
            val provider = GalleryActivity::class.java.getDeclaredField("mGalleryProvider").apply { isAccessible = true }
                .get(activity) as GalleryProvider
            checkNotNull(provider.acquireCachedImage(1)).release()
            // This small fixture fits both retention tiers. Critical pressure must still
            // evict the cached reference without invalidating the bound, zoomed texture.
            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
            checkNotNull(provider.acquireCachedImage(1)).release()
            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            checkNotNull(provider.acquireCachedImage(1)).release()
            activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
            assertNull(provider.acquireCachedImage(1))
        }
        assertEquals(drag, state("trim-visible"))
        val shot = automation.takeScreenshot()
        File(ctx.cacheDir, "gesture-pan.png").outputStream().use { shot.compress(Bitmap.CompressFormat.PNG, 100, it) }
        shot.recycle()
        touch(.5f, .25f, twice = true)
        val reset = state("menu-double")
        assertNotEquals(drag.first, reset.first, .001f)
        touch(.5f, .75f)
        assertEquals(reset, state("slider-open", slider = true))
        touch(.5f, .75f)
        assertEquals(reset, state("slider-closed"))
        touch(.15f, .75f)
        assertEquals(fit, state("single-next", 2))
        touch(.15f, .25f)
        assertEquals(fit, state("single-prev"))
        touch(.5f, .25f)
        var dialog: View? = null
        for (attempt in 1..60) {
            Thread.sleep(50)
            inst.runOnMainSync {
                dialog = WindowInspector.getGlobalWindowViews().singleOrNull {
                    it.hasWindowFocus() && it.findViewById<View>(R.id.one_hand_taps)?.isShown == true
                }
            }
            if (dialog != null) break
        }
        inst.runOnMainSync {
            checkNotNull(dialog) { "Menu did not open" }
            check(dialog!!.findViewById<View>(android.R.id.button2).performClick())
        }
        assertEquals(fit, state("menu-cancel"))
    }

    @Test fun chineseDark() = exercise("zh-CN", true)
    @Test fun englishLight() = exercise("en", false)
    @Test fun chineseLight() = exercise("zh-CN", false)
    @Test fun englishDark() = exercise("en", true)

    private fun exercise(language: String, dark: Boolean, gestures: Boolean = false) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        val keys = listOf("one_hand_taps", "guide_gallery", "screen_rotation", "reading_direction", "double_page_mode",
            "double_page_offset", "page_scaling", "start_position", "read_theme", "keep_screen_on", "gallery_show_clock",
            "gallery_show_progress", "gallery_show_battery", "gallery_page_interval", "turn_page_interval", "volume_page",
            "volume_page_interval", "reserve_volume_page", "reading_fullscreen", "custom_screen_lightness", "screen_lightness")
        val saved = keys.associateWith { prefs.all[it] }
        val locale = ctx.testLocales()
        val name = "$language-${if (dark) "dark" else "light"}"
        val archive = File.createTempFile("one-hand", ".cbz", ctx.externalCacheDir)
        try {
            prefs.edit().remove("one_hand_taps").apply()
            assertFalse(Settings.oneHandTaps)
            if (gestures) prefs.edit().putBoolean("one_hand_taps", true).apply()
            Settings.putGuideGallery(false)
            Settings.putReadingDirection(0)
            Settings.putDoublePageMode(0)
            Settings.putPageScaling(GalleryView.SCALE_FIT)
            Settings.putReadTheme(if (dark) 1 else 2)
            inst.runOnMainSync { ctx.setTestLocales(LocaleListCompat.forLanguageTags(language)) }
            ZipOutputStream(archive.outputStream()).use { zip ->
                val bitmap = Bitmap.createBitmap(480, 800, Bitmap.Config.ARGB_8888)
                repeat(7) {
                    bitmap.eraseColor(0xff407066.toInt() + it * 0x10100)
                    zip.putNextEntry(ZipEntry("$it.png"))
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    zip.closeEntry()
                }
                bitmap.recycle()
            }
            val intent = Intent(ctx, GalleryActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = FileProvider.getUriForFile(ctx, ctx.packageName + ".fileprovider", archive)
            }
            ActivityScenario.launch<GalleryActivity>(intent).use { scenario ->
                scenario.onActivity {
                    activity = it
                    val config = it.resources.configuration
                    assertEquals(dark, config.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES)
                    assertEquals(language.substringBefore('-'), config.locales[0].language)
                }
                awaitPage(0)
                if (gestures) return@use gestures()
                tap(.85f, .25f)
                awaitPage(1)
                options(true, 0, cancel = true)
                assertFalse(Settings.oneHandTaps)
                options(true, 0, screenshot = name)
                assertTrue(Settings.oneHandTaps)
                tap(.15f, .75f)
                awaitPage(2)
                tap(.15f, .25f)
                awaitPage(1)
                scenario.recreate()
                scenario.onActivity { activity = it }
                awaitPage(1)
                tap(.85f, .25f)
                awaitPage(0)
                options(true, 1)
                tap(.85f, .75f)
                val initial = awaitPage(1)
                tap(.5f, .76f)
                inst.runOnMainSync { assertTrue(activity.findViewById<View>(R.id.seek_bar_panel).isShown) }
                tap(.5f, .76f)
                tap(.85f, .75f, twice = true)
                val zoom = awaitPage(1)
                assertNotEquals(initial, zoom, .001f)
                options(true, 2)
                // Scroll mode reports the last visible page, which depends on the viewport height.
                var before = 0
                inst.runOnMainSync { before = activity.findViewById<SeekBar>(R.id.seek_bar).progress }
                assertTrue(before > 0)
                tap(.15f, .75f)
                var after = 0
                inst.runOnMainSync { after = activity.findViewById<SeekBar>(R.id.seek_bar).progress }
                check(after < before) { "scroll $before -> $after" }
                awaitPage(after)
                options(false, 0)
                assertFalse(Settings.oneHandTaps)
                tap(.85f, .25f)
                awaitPage(1)
                Log.i("OneHand", "$name default/cancel/left/recreate/right/RTL/slider OK, double tap scale=$initial->$zoom, scroll UP and off OK")
            }
        } finally {
            archive.delete()
            inst.runOnMainSync { ctx.setTestLocales(locale) }
            val edit = prefs.edit()
            saved.forEach { (key, value) ->
                when (value) {
                    null -> edit.remove(key)
                    is Boolean -> edit.putBoolean(key, value)
                    is Int -> edit.putInt(key, value)
                    is String -> edit.putString(key, value)
                }
            }
            check(edit.commit())
        }
    }
}
