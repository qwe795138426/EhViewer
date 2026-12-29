package com.hippo.ehviewer.ui

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.DoublePageMode
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.widget.ReversibleSeekBar
import com.hippo.ehviewer.widget.SeekBarPanel
import com.hippo.glgallery.GalleryView
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ReaderSeekPreviewTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext
    private var downTime = 0L

    private fun ReversibleSeekBar.touch(action: Int, fraction: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val event = MotionEvent.obtain(downTime, now, action, fraction * width, height / 2f, 0)
        try {
            dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    @Test fun singlePageTracksFingerInsideNarrowDarkPanel() = inst.runOnMainSync {
        val config = Configuration(context.resources.configuration).apply {
            fontScale = 1.4f
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or Configuration.UI_MODE_NIGHT_YES
        }
        val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.AppTheme_Gallery)
        val panel = LayoutInflater.from(themed).inflate(R.layout.activity_gallery, null)
            .findViewById<SeekBarPanel>(R.id.seek_bar_panel)
        val bar = panel.findViewById<ReversibleSeekBar>(R.id.seek_bar)
        val preview = panel.findViewById<TextView>(R.id.reader_seek_preview)
        val actions = panel.findViewById<View>(R.id.reader_actions)
        val density = themed.resources.displayMetrics.density
        val width = (320 * density).roundToInt()
        fun layout() {
            panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            panel.layout(0, 0, width, panel.measuredHeight)
        }
        panel.visibility = View.VISIBLE
        bar.max = 0
        bar.setReverse(true)
        layout()
        val height = panel.height
        bar.touch(MotionEvent.ACTION_DOWN, 0f)
        panel.showPreview(0, 0, 1)
        layout()
        assertEquals("1/1  ·  100%  ·  ±0", preview.text.toString())
        assertEquals(height, panel.height)
        assertTrue(ColorUtils.calculateContrast(preview.currentTextColor, themed.getColor(R.color.action_tone)) >= 4.5)
        assertTrue(bar.height >= (48 * density).roundToInt())
        assertTrue((preview.parent as View).bottom <= (bar.parent as View).top)
        val left = preview.x
        assertTrue(left >= 0f)
        bar.touch(MotionEvent.ACTION_MOVE, 1f)
        assertTrue(preview.x > left && preview.x + preview.width <= actions.width)
        bar.touch(MotionEvent.ACTION_CANCEL, 1f)
        panel.hidePreview()
        assertEquals(View.VISIBLE, actions.visibility)
    }

    @Test fun leftToRightDrag() = exercise(GalleryView.LAYOUT_LEFT_TO_RIGHT)
    @Test fun rightToLeftDrag() = exercise(GalleryView.LAYOUT_RIGHT_TO_LEFT)

    private fun exercise(direction: Int) {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(context.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val archive = File.createTempFile("seek", ".cbz", context.externalCacheDir)
        val guide = Settings.guideGallery
        val originalDirection = Settings.readingDirection
        val spread = Settings.doublePageMode
        val interval = Settings.turnPageInterval
        try {
            Settings.putGuideGallery(false)
            Settings.putReadingDirection(direction)
            Settings.putDoublePageMode(DoublePageMode.NEVER)
            Settings.putTurnPageInterval(60)
            ZipOutputStream(archive.outputStream()).use { zip ->
                val image = Bitmap.createBitmap(120, 200, Bitmap.Config.ARGB_8888)
                repeat(9) {
                    zip.putNextEntry(ZipEntry("$it.png"))
                    image.compress(Bitmap.CompressFormat.PNG, 100, zip)
                    zip.closeEntry()
                }
                image.recycle()
            }
            val intent = Intent(context, GalleryActivity::class.java).apply {
                action = Intent.ACTION_VIEW
                data = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", archive)
            }
            ActivityScenario.launch<GalleryActivity>(intent).use { reader ->
                fun awaitPage(page: Int) {
                    repeat(100) {
                        var ready = false
                        reader.onActivity {
                            ready = it.findViewById<TextView>(R.id.progress).text.toString() == "$page/9" &&
                                it.findViewById<View>(R.id.seek_bar).width > 0
                        }
                        if (ready) return
                        Thread.sleep(50)
                    }
                    fail("Reader did not display page $page")
                }
                val first = if (direction == GalleryView.LAYOUT_RIGHT_TO_LEFT) 1f else 0f
                val last = 1f - first
                awaitPage(1)
                reader.onActivity { it.onTapSliderArea() }
                inst.waitForIdleSync()
                reader.onActivity { activity ->
                    val bar = activity.findViewById<ReversibleSeekBar>(R.id.seek_bar)
                    val preview = activity.findViewById<TextView>(R.id.reader_seek_preview)
                    val play = activity.findViewById<View>(R.id.auto_transfer)
                    assertTrue(play.performClick())
                    bar.touch(MotionEvent.ACTION_DOWN, first)
                    bar.touch(MotionEvent.ACTION_MOVE, .5f)
                    assertTrue(preview.isShown)
                    assertEquals("5/9  ·  55%  ·  +4", preview.text.toString())
                    assertEquals("1/9", activity.findViewById<TextView>(R.id.progress).text.toString())
                    assertEquals(activity.getString(R.string.reader_pause), play.contentDescription)
                }
                inst.waitForIdleSync()
                Thread.sleep(420)
                reader.onActivity { activity ->
                    val header = activity.findViewById<View>(R.id.gallery_header)
                    val top = androidx.core.view.ViewCompat.getRootWindowInsets(header)!!
                        .getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
                    for (id in listOf(R.id.clock, R.id.battery, R.id.progress)) {
                        val view = activity.findViewById<View>(id)
                        if (view.isShown) assertTrue("Header overlaps status bar", view.top >= top)
                    }
                }
                val shot = checkNotNull(inst.uiAutomation.takeScreenshot())
                File(context.cacheDir, "reader-seek-$direction.png").outputStream().use {
                    shot.compress(Bitmap.CompressFormat.PNG, 100, it)
                }
                shot.recycle()
                reader.onActivity { activity ->
                    val bar = activity.findViewById<ReversibleSeekBar>(R.id.seek_bar)
                    val preview = activity.findViewById<TextView>(R.id.reader_seek_preview)
                    val play = activity.findViewById<View>(R.id.auto_transfer)
                    val back = activity.findViewById<View>(R.id.reader_return)
                    bar.touch(MotionEvent.ACTION_CANCEL, .5f)
                    assertEquals(0, bar.progress)
                    assertFalse(preview.isShown || back.isClickable)
                    assertEquals(activity.getString(R.string.reader_pause), play.contentDescription)
                    bar.touch(MotionEvent.ACTION_DOWN, first)
                    bar.touch(MotionEvent.ACTION_MOVE, .5f)
                    bar.touch(MotionEvent.ACTION_UP, last)
                    assertFalse(preview.isShown)
                    assertEquals(activity.getString(R.string.reader_play), play.contentDescription)
                }
                awaitPage(9)
                reader.onActivity { activity ->
                    val bar = activity.findViewById<ReversibleSeekBar>(R.id.seek_bar)
                    val back = activity.findViewById<TextView>(R.id.reader_return)
                    bar.touch(MotionEvent.ACTION_DOWN, last)
                    bar.touch(MotionEvent.ACTION_MOVE, first)
                    assertEquals("1/9  ·  11%  ·  −8", activity.findViewById<TextView>(R.id.reader_seek_preview).text.toString())
                    bar.cancelTracking()
                    bar.touch(MotionEvent.ACTION_UP, .5f)
                    assertEquals(8, bar.progress)
                    assertEquals(activity.getString(R.string.return_to_page, 1), back.text.toString())
                    assertTrue(back.performClick())
                }
                awaitPage(1)
            }
        } finally {
            Settings.putGuideGallery(guide)
            Settings.putReadingDirection(originalDirection)
            Settings.putDoublePageMode(spread)
            Settings.putTurnPageInterval(interval)
            archive.delete()
        }
    }
}
