package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Rect
import android.util.Xml
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.card.MaterialCardView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.widget.SearchBar
import com.hippo.view.ViewTransition
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.xmlpull.v1.XmlPullParser

/** Inflate production views only. No Activity launch, queries, image requests or download writes. */
class GalleryPresentationTest {
    @Test fun shelfAndRecoveryAcrossWidths() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync {
            for (width in listOf(320, 600, 960)) for (theme in listOf("day", "night", "black")) {
                val config = Configuration().apply {
                    setLocale(Locale.SIMPLIFIED_CHINESE)
                    screenWidthDp = width
                    screenHeightDp = if (width == 960) 720 else 800
                    smallestScreenWidthDp = minOf(width, screenHeightDp)
                    orientation = if (width == 960) Configuration.ORIENTATION_LANDSCAPE else Configuration.ORIENTATION_PORTRAIT
                    uiMode = if (theme == "day") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
                    fontScale = if (width == 320) 1.4f else 1f
                }
                val ctx = ContextThemeWrapper(inst.targetContext.createConfigurationContext(config), R.style.AppTheme)
                if (theme == "black") ctx.theme.applyStyle(R.style.ThemeOverlay_Black, true)
                val inflater = LayoutInflater.from(ctx)
                fun dp(n: Int) = (ctx.resources.displayMetrics.density * n).roundToInt()
                fun View.place(w: Int, h: Int? = null) {
                    measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        h?.let { View.MeasureSpec.makeMeasureSpec(it, View.MeasureSpec.EXACTLY) } ?: View.MeasureSpec.UNSPECIFIED)
                    layout(0, 0, measuredWidth, measuredHeight)
                }
                fun ViewGroup.box(id: Int): Rect {
                    val child = findViewById<View>(id)
                    return Rect(0, 0, child.width, child.height).also { offsetDescendantRectToMyCoords(child, it) }
                }
                // Use the scene's actual CardView.Search attributes without instantiating its Activity-bound ContentLayout.
                val bar = ctx.resources.getLayout(R.layout.scene_gallery_list).use { parser ->
                    while (parser.next() != XmlPullParser.END_DOCUMENT) {
                        if (parser.eventType == XmlPullParser.START_TAG && parser.name == SearchBar::class.java.name) break
                    }
                    check(parser.eventType == XmlPullParser.START_TAG)
                    SearchBar(ctx, Xml.asAttributeSet(parser))
                }
                bar.setTitle(ctx.getString(R.string.browse_search))
                BrowseSources(bar, {}, {}).bind(R.id.nav_homepage, true)
                bar.place(dp(width) - 2 * ctx.resources.getDimensionPixelSize(R.dimen.gallery_search_bar_margin_h))
                assertEquals(0, bar.strokeWidth)
                assertTrue(bar.box(R.id.source_latest).height() >= dp(48))
                assertTrue(bar.box(R.id.open_saved).width() >= dp(48))
                assertTrue(bar.box(R.id.search_menu).bottom <= bar.box(R.id.source_latest).top)

                val row = inflater.inflate(R.layout.item_download, null) as MaterialCardView
                row.findViewById<TextView>(R.id.title).text = "海岸植物图鉴 · 第二卷"
                row.findViewById<TextView>(R.id.uploader).text = "自然观察小组"
                row.findViewById<TextView>(R.id.category).text = "图鉴"
                row.findViewById<TextView>(R.id.state).text = "已完成"
                row.findViewById<ImageView>(R.id.stop).visibility = View.GONE
                assertEquals(0, row.strokeWidth)
                if (theme == "black") assertEquals(Color.BLACK, row.cardBackgroundColor.defaultColor)
                // Reuse the same view in a narrow column, then a wide one, then back again.
                for (column in listOf(230, 440, 230)) {
                    row.place(dp(column))
                    val handle = row.box(R.id.move)
                    val start = row.box(R.id.start)
                    val meta = row.box(R.id.download_meta)
                    assertTrue(meta.width() > 0 && !Rect.intersects(meta, handle) && !Rect.intersects(meta, start))
                    assertTrue(handle.right <= start.left && start.right <= row.width)
                    assertTrue(handle.width() >= dp(48) && start.height() >= dp(48))
                    assertTrue(row.box(R.id.category).bottom <= handle.top)
                }

                val detail = inflater.inflate(R.layout.scene_gallery_detail, null) as ViewGroup
                detail.findViewById<TextView>(R.id.title).text = "海岸植物图鉴 · 第二卷"
                detail.findViewById<View>(R.id.detail_summary).visibility = View.VISIBLE
                detail.place(dp(width), dp(720))
                val thumb = detail.box(R.id.thumb)
                val read = detail.box(R.id.read)
                assertTrue(read.width() >= dp(48) && read.height() >= dp(48))
                if (width >= 600) assertTrue(thumb.right < read.left) else assertTrue(thumb.bottom < read.top)
                val failure = detail.findViewById<View>(R.id.detail_failure)
                ViewTransition(detail.findViewById<View>(R.id.scroll_view), detail.findViewById<View>(R.id.progress_view), failure).showView(2, false)
                detail.findViewById<TextView>(R.id.tip).text = "合成错误说明\n".repeat(24)
                detail.findViewById<View>(R.id.open_download).visibility = View.VISIBLE
                detail.place(dp(width), dp(280))
                val button = detail.box(R.id.open_download)
                assertTrue(button.height() >= dp(48) && button.bottom <= detail.height)
                assertTrue(button.top >= detail.box(R.id.back_action).bottom)
            }
        }
    }
}
