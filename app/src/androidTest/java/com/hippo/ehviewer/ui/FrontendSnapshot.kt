package com.hippo.ehviewer.ui

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.descendants
import com.google.android.material.chip.Chip
import com.google.android.material.navigation.NavigationView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.ui.scene.bindReadPosition
import com.hippo.ehviewer.widget.AdvanceSearchTable
import com.hippo.ehviewer.widget.SearchBar
import com.hippo.ehviewer.widget.filterSummary
import java.io.File
import java.util.Locale
import org.junit.Assert.*

internal class FrontendSnapshot(private val host: MainActivity, private val zh: Boolean, private val dark: Boolean) {
    private val configuration = Configuration().apply {
        setLocale(if (zh) Locale.SIMPLIFIED_CHINESE else Locale.US)
        fontScale = 1.4f
        screenWidthDp = 320
        uiMode = if (dark) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
    }
    private val ctx = ContextThemeWrapper(host.createConfigurationContext(configuration), R.style.AppTheme)
    private val inflater = LayoutInflater.from(ctx)
    private val density = ctx.resources.displayMetrics.density
    private val width = (320 * density).toInt()
    private val min = (48 * density).toInt()

    private fun View.save(part: String, height: Int = 0) {
        measure(View.MeasureSpec.makeMeasureSpec(this@FrontendSnapshot.width, View.MeasureSpec.EXACTLY),
            if (height == 0) View.MeasureSpec.UNSPECIFIED else View.MeasureSpec.makeMeasureSpec((height * density).toInt(), View.MeasureSpec.EXACTLY))
        layout(0, 0, measuredWidth, measuredHeight)
        val bitmap = Bitmap.createBitmap(measuredWidth, measuredHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(if (dark) Color.rgb(33, 33, 33) else Color.WHITE)
        draw(canvas)
        val file = "frontend-$part-${if (zh) "zh" else "en"}-${if (dark) "dark" else "light"}.png"
        File(host.cacheDir, file).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun View.checkSize() {
        assertTrue("$this ${width}x$height < $min", width >= min && height >= min)
    }

    fun capture() {
        val nav = inflater.inflate(R.layout.activity_main, null).findViewById<NavigationView>(R.id.nav_view)
        nav.getHeaderView(0).findViewById<TextView>(R.id.display_name).text = "Summer Studio"
        host.selectDestination(nav, R.id.nav_history)
        nav.save("nav", 640)
        assertTrue(nav.checkedItem!!.isChecked && nav.checkedItem!!.actionView!!.visibility == View.VISIBLE)
        nav.findViewById<View>(R.id.nav_history).checkSize()
        nav.findViewById<View>(R.id.night_mode).checkSize()

        val search = SearchBar(ctx)
        search.setTitle(if (zh) "夏日旅行" else "Summer")
        search.setLeftDrawable(androidx.appcompat.graphics.drawable.DrawerArrowDrawable(ctx))
        search.findViewById<ImageView>(R.id.search_action).setImageResource(R.drawable.baseline_filter_active_24)
        search.findViewById<ImageView>(R.id.toggle_layout).apply {
            visibility = View.VISIBLE
            setImageResource(R.drawable.baseline_view_module_24)
        }
        val query = ListUrlBuilder(category = EhUtils.MANGA, minRating = 4, pageFrom = 16, pageTo = 80, advanceSearch = AdvanceSearchTable.STO)
        search.findViewById<View>(R.id.active_filters).visibility = View.VISIBLE
        val summary = search.findViewById<TextView>(R.id.filter_summary)
        summary.text = query.filterSummary(ctx)
        search.save("search")
        summary.checkSize()
        assertTrue(summary.lineCount in 1..2 && summary.layout.getEllipsisCount(summary.lineCount - 1) == 0)
        search.findViewById<View>(R.id.clear_filters).checkSize()

        val header = inflater.inflate(R.layout.gallery_detail_header, null)
        header.findViewById<TextView>(R.id.title).text = if (zh) "夏日列车：沿着海岸线的漫长旅途" else "The Long Journey Home"
        header.findViewById<TextView>(R.id.uploader).text = "Summer Studio"
        header.findViewById<TextView>(R.id.category).text = ctx.getString(R.string.quick_manga)
        header.findViewById<ImageView>(R.id.thumb).setImageResource(R.drawable.sadpanda_low_poly)
        val read = header.findViewById<TextView>(R.id.read)
        read.bindReadPosition(9999, 128)
        assertTrue(read.text.contains("128 / 128"))
        read.bindReadPosition(0, 128)
        assertNull(read.contentDescription)
        read.bindReadPosition(47, 128)
        header.findViewById<TextView>(R.id.download).setText(R.string.download)
        header.save("detail")
        read.checkSize()
        header.findViewById<View>(R.id.download).checkSize()
        assertEquals(2, read.lineCount)
        assertTrue(read.contentDescription.contains("48"))

        val menu = inflater.inflate(R.layout.dialog_gallery_menu, null) as ViewGroup
        ReaderLayoutChoices(menu, 1, 2)
        val content = menu.findViewById<LinearLayout>(R.id.reader_layout_page)
        menu.save("reader")
        assertEquals(R.id.reading_direction, content.getChildAt(0).labelFor)
        assertTrue(menu.findViewById<View>(R.id.screen_lightness).contentDescription.isNotBlank())
        val chips = content.descendants.filterIsInstance<Chip>().toList()
        assertEquals(6, chips.size)
        assertEquals(2, chips.count { it.isChecked })
        for (chip in chips) {
            chip.checkSize()
            assertTrue(chip.isCheckable && chip.contentDescription.isNotBlank())
            assertTrue(chip.right <= (chip.parent as View).width)
        }
    }
}
