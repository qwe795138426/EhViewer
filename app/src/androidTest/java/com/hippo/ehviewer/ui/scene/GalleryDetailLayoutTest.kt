package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.widget.SimpleRatingView
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDetailLayoutTest {
    @Test fun narrowBookDetailsKeepActionsReachable() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                val config = Configuration().apply {
                    setLocale(locale)
                    fontScale = 1.4f
                    screenWidthDp = 320
                }
                val context = ContextThemeWrapper(instrumentation.targetContext.createConfigurationContext(config), R.style.AppTheme)
                val root = LayoutInflater.from(context).inflate(R.layout.scene_gallery_detail, null) as ViewGroup
                fun text(id: Int) = root.findViewById<TextView>(id)
                fun bounds(id: Int): Rect {
                    val view = root.findViewById<View>(id)
                    return Rect(0, 0, view.width, view.height).also { root.offsetDescendantRectToMyCoords(view, it) }
                }
                fun dp(value: Int) = (value * context.resources.displayMetrics.density).roundToInt()
                root.findViewById<View>(R.id.detail_summary).visibility = View.VISIBLE
                text(R.id.title).text = "海边列车 · A Long Journey Home"
                text(R.id.artist_credit).apply {
                    visibility = View.VISIBLE
                    text = context.getString(R.string.artist_credit, "Summer Studio")
                }
                text(R.id.uploader).text = context.getString(R.string.upload_credit, "Lin")
                text(R.id.category).bindDetailCategory(EhUtils.MANGA)
                root.findViewById<SimpleRatingView>(R.id.rating).rating = 4.5f
                text(R.id.rating_text).text = context.getString(R.string.rating_summary, 4.5f, 1234)
                text(R.id.pages).text = context.resources.getQuantityString(R.plurals.page_count, 1024, 1024)
                text(R.id.language).text = "Japanese"
                text(R.id.size).text = "257.8 MB"
                text(R.id.favoredTimes).text = context.getString(R.string.favored_times, 1234)
                text(R.id.posted).text = "2026-08-17"
                text(R.id.read).bindReadPosition(47, 1024)
                text(R.id.download).setText(R.string.download_state_downloading)
                text(R.id.torrent).text = context.getString(R.string.torrent_count, 123)
                root.measure(View.MeasureSpec.makeMeasureSpec(dp(320), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(dp(480), View.MeasureSpec.EXACTLY))
                root.layout(0, 0, root.measuredWidth, root.measuredHeight)

                for (id in listOf(R.id.back_action, R.id.other_actions, R.id.category, R.id.uploader, R.id.artist_credit,
                    R.id.rate, R.id.info, R.id.read, R.id.download, R.id.heart_group, R.id.open_comments, R.id.share,
                    R.id.torrent, R.id.archive, R.id.similar, R.id.previews, R.id.comments)) {
                    val box = bounds(id)
                    val name = context.resources.getResourceEntryName(id)
                    assertTrue("$name $box", box.width() >= dp(48) && box.height() >= dp(48))
                    assertTrue("$name $box", box.left >= 0 && box.right <= root.width)
                }
                assertTrue(bounds(R.id.header_content).bottom <= bounds(R.id.rate).top)
                assertTrue(bounds(R.id.info).bottom <= bounds(R.id.read).top)
                assertTrue(bounds(R.id.read).bottom <= bounds(R.id.open_comments).top)
                assertEquals(2, text(R.id.read).lineCount)
                assertEquals(1, text(R.id.open_comments).lineCount)
                assertEquals(0, text(R.id.open_comments).layout.getEllipsisCount(0))
                assertEquals(1, text(R.id.pages).lineCount)
                val toolbar = bounds(R.id.back_action)
                val scroll = root.findViewById<ScrollView>(R.id.scroll_view)
                scroll.scrollTo(0, scroll.getChildAt(0).height)
                assertTrue(scroll.scrollY > 0)
                assertEquals(toolbar, bounds(R.id.back_action))
                assertTrue(bounds(R.id.comments).bottom <= root.height)
            }
        }
    }
}
