package com.hippo.ehviewer.widget

import android.content.res.Configuration
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.ChipGroup
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickFiltersTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private fun context(scale: Float = 1f) = ContextThemeWrapper(
        inst.targetContext.createConfigurationContext(Configuration().apply { fontScale = scale }), R.style.AppTheme,
    )

    @Test fun combineEditAndReset() = inst.runOnMainSync {
        val source = ListUrlBuilder(mode = ListUrlBuilder.MODE_SUBSCRIPTION, advanceSearch = AdvanceSearchTable.STO)
        source.keyword = "travel"
        source.setIndex("42")
        source.setJumpTo("2024")
        val sheet = QuickFilters(context(), source)
        sheet.panel.findViewById<ChipGroup>(R.id.quick_category).getChildAt(1).performClick()
        sheet.panel.findViewById<ChipGroup>(R.id.quick_rating).getChildAt(3).performClick()
        sheet.panel.findViewById<ChipGroup>(R.id.quick_pages).getChildAt(3).performClick()
        val selected = sheet.selection().withKeyword("sea")
        val url = Uri.parse(selected.build())
        assertEquals(ListUrlBuilder.MODE_SUBSCRIPTION, selected.mode)
        assertEquals(EhUtils.MANGA, selected.category)
        assertEquals("sea", url.getQueryParameter("f_search"))
        assertEquals("4", url.getQueryParameter("f_srdd"))
        assertEquals("101", url.getQueryParameter("f_spf"))
        assertEquals("on", url.getQueryParameter("f_sto"))
        assertNull(url.getQueryParameter("next"))
        assertNull(url.getQueryParameter("seek"))
        assertEquals(-1, source.pageFrom)
        assertEquals("travel", source.keyword)
        sheet.panel.findViewById<View>(R.id.quick_reset).performClick()
        assertFalse(sheet.selection().hasFilters)
        assertEquals("travel", sheet.selection().keyword)
    }

    @Test fun presetKeepsCurrentSearchAndRestoresCustomFlags() = inst.runOnMainSync {
        val ctx = context()
        val prefs = ctx.getSharedPreferences("test_only_filter_presets", 0)
        prefs.edit().clear().apply()
        val presets = FilterPresets(prefs)
        val original = ListUrlBuilder(category = EhUtils.MANGA or EhUtils.DOUJINSHI, minRating = 4,
            advanceSearch = AdvanceSearchTable.STO, pageFrom = 50, pageTo = 300).withKeyword("private-original-query")
        original.setIndex("999")
        assertTrue(presets.save("long", original))
        assertFalse(presets.save("long", original.copy(minRating = 2)))
        assertFalse(prefs.all.toString().contains("private-original-query"))
        val target = ListUrlBuilder(mode = ListUrlBuilder.MODE_SUBSCRIPTION).withKeyword("new")
        val sheet = QuickFilters(ctx, target, FilterPresets(prefs))
        assertFalse(sheet.panel.findViewById<View>(R.id.save_preset).isEnabled)
        val chip = sheet.panel.findViewById<ChipGroup>(R.id.filter_presets).getChildAt(0)
        chip.performClick()
        assertTrue(sheet.panel.findViewById<View>(R.id.save_preset).isEnabled)
        assertEquals(original.withKeyword("new").copy(mode = ListUrlBuilder.MODE_SUBSCRIPTION), sheet.selection())
        assertFalse(target.hasFilters)
        sheet.panel.findViewById<View>(R.id.quick_reset).performClick()
        assertEquals(target, sheet.selection())
        chip.performClick()
        assertEquals(300, sheet.selection().pageTo)
        presets.remove("long")
        assertTrue(FilterPresets(prefs).entries().isEmpty())
    }

    @Test fun advancedRoundTrip() = inst.runOnMainSync {
        val editor = SearchLayout(context())
        for ((from, to) in listOf(101 to -1, -1 to 40, 55 to 250, -1 to -1)) {
            val draft = ListUrlBuilder(category = EhUtils.MANGA or EhUtils.DOUJINSHI, pageFrom = from, pageTo = to, minRating = 4, advanceSearch = 0)
            val selected = QuickFilters(context(), draft).selection()
            editor.editFilters(selected)
            val result = ListUrlBuilder()
            editor.formatListUrlBuilder(result, null)
            assertEquals(draft, result)
        }
    }

    @Test fun narrowLayout() = inst.runOnMainSync {
        val ctx = context(1.4f)
        val density = ctx.resources.displayMetrics.density
        val width = (320 * density).toInt()
        val panel = QuickFilters(ctx, ListUrlBuilder()).panel
        val inflater = LayoutInflater.from(ContextThemeWrapper(ctx, R.style.AppTheme_Gallery))
        val reader = inflater.inflate(R.layout.activity_gallery, null).findViewById<View>(R.id.seek_bar_panel)
        reader.findViewById<TextView>(R.id.reader_return).apply {
            visibility = View.VISIBLE
            text = ctx.getString(R.string.return_to_page, 1000)
        }
        for (view in listOf(panel, reader)) {
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, width, view.measuredHeight)
        }
        for (id in listOf(R.id.quick_category, R.id.quick_rating, R.id.quick_pages)) {
            val group = panel.findViewById<ChipGroup>(id)
            for (i in 0 until group.childCount) assertTrue(group.getChildAt(i).right <= group.width)
        }
        for (id in listOf(R.id.reader_jump, R.id.reader_return, R.id.reader_tools, R.id.auto_transfer, R.id.seek_bar)) {
            val button = reader.findViewById<View>(id)
            assertTrue(button.right <= width && button.width >= 48 * density && button.height >= 48 * density)
        }
    }
}
