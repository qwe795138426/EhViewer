package com.hippo.ehviewer.widget

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.widget.TextView
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.ehviewer.R
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BulkBarTest {
    @Test fun actionsFitNarrowLargeTextAndScrollOnShortScreens() {
        val inst = InstrumentationRegistry.getInstrumentation()
        inst.runOnMainSync {
            for (locale in listOf(Locale.US, Locale.SIMPLIFIED_CHINESE)) {
                for (dark in listOf(true, false)) {
                    val config = Configuration().apply {
                        setLocale(locale)
                        fontScale = 1.4f
                        uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
                    }
                    val ctx = ContextThemeWrapper(inst.targetContext.createConfigurationContext(config), R.style.AppTheme)
                    fun dp(size: Int) = (size * ctx.resources.displayMetrics.density).roundToInt()
                    for (downloads in listOf(false, true)) {
                        val bar = LayoutInflater.from(ctx).inflate(R.layout.bulk_bar, null) as BulkBar
                        bar.bind(EasyRecyclerView(ctx), downloads) { error("Unselected action was triggered") }
                        bar.visibility = View.VISIBLE
                        bar.findViewById<TextView>(R.id.bulk_count).text = ctx.getString(R.string.bulk_selected, 1234)
                        fun size(width: Int, height: Int) {
                            bar.measure(MeasureSpec.makeMeasureSpec(dp(width), MeasureSpec.EXACTLY),
                                MeasureSpec.makeMeasureSpec(dp(height), MeasureSpec.AT_MOST))
                            bar.layout(0, 0, bar.measuredWidth, bar.measuredHeight)
                            assertTrue(bar.height in 1..dp(height) / 2)
                        }
                        size(320, 700)
                        val actions = bar.descendants.filter { it.visibility == View.VISIBLE && it.isClickable }.toList()
                        assertEquals(if (downloads) 7 else 5, actions.size)
                        for (action in actions) {
                            assertTrue(action.isFocusable && action.height >= dp(48) && action.width >= dp(48))
                            if (action is TextView) {
                                assertTrue(action.text.isNotBlank())
                                assertTrue((0 until action.lineCount).all { action.layout.getEllipsisCount(it) == 0 })
                            }
                        }
                        assertTrue(!bar.canScrollVertically(1))
                        val bitmap = Bitmap.createBitmap(bar.width, bar.height, Bitmap.Config.ARGB_8888)
                        bar.draw(Canvas(bitmap))
                        val name = "bulk-${locale.language}-${if (dark) "dark" else "light"}-${if (downloads) "downloads" else "favorites"}"
                        File(inst.targetContext.cacheDir, "$name.png").outputStream().use {
                            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                        }
                        bitmap.recycle()
                        size(520, 180)
                        assertTrue(bar.canScrollVertically(1))
                        bar.scrollTo(0, Int.MAX_VALUE / 2)
                        assertTrue(!bar.canScrollVertically(1) && bar.canScrollVertically(-1))
                    }
                }
            }
        }
    }
}
