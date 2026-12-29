package com.hippo.ehviewer.widget

import android.content.res.Configuration
import android.net.ConnectivityManager
import android.net.Uri
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.CheckBox
import androidx.core.view.children
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.ui.MainActivity
import com.hippo.ehviewer.ui.scene.GalleryListScene
import com.hippo.widget.ContentLayout
import java.util.Locale
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QuickFilterRemovalTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val flags = AdvanceSearchTable.SH or AdvanceSearchTable.STO or AdvanceSearchTable.SFL or
        AdvanceSearchTable.SFU or AdvanceSearchTable.SFT
    private val custom = ListUrlBuilder(category = EhUtils.MANGA or EhUtils.DOUJINSHI, minRating = 4,
        pageFrom = 37, pageTo = 215, advanceSearch = flags)

    private val QuickFilters.selected get() = panel.findViewById<ChipGroup>(R.id.quick_selected_filters)

    private fun QuickFilters.remove(label: String) {
        val chip = selected.children.filterIsInstance<Chip>().single { it.text.toString() == label }
        assertTrue(chip.performClick())
        assertFalse(selected.children.filterIsInstance<Chip>().any { it.text.toString() == label })
    }

    @Test fun removeFlagsAndGroupsIndependently() = inst.runOnMainSync {
        val source = custom.copy(mode = ListUrlBuilder.MODE_SUBSCRIPTION).withKeyword("travel")
        source.setIndex("123", false)
        source.setJumpTo("2025-01-01")
        val before = source.copy()
        val sheet = QuickFilters(ContextThemeWrapper(ctx, R.style.AppTheme), source)
        val hide = sheet.panel.findViewById<CheckBox>(R.id.hide_finished)
        hide.visibility = View.VISIBLE
        hide.isChecked = true
        assertEquals(9, sheet.selected.childCount)
        var expected = source.withKeyword("travel")
        val options = listOf(
            AdvanceSearchTable.SFU to ctx.getString(R.string.filter_ignore, ctx.getString(R.string.search_sfu)),
            AdvanceSearchTable.STO to ctx.getString(R.string.filter_torrents),
            AdvanceSearchTable.SFL to ctx.getString(R.string.filter_ignore, ctx.getString(R.string.search_sfl)),
            AdvanceSearchTable.SH to ctx.getString(R.string.filter_expunged),
            AdvanceSearchTable.SFT to ctx.getString(R.string.filter_ignore, ctx.getString(R.string.search_sft)),
        )
        for ((flag, label) in options) {
            sheet.remove(label)
            expected = expected.copy(advanceSearch = expected.advanceSearch and flag.inv())
            assertEquals(expected, sheet.selection())
            assertTrue(hide.isChecked)
        }
        val url = Uri.parse(sheet.selection().build())
        assertEquals("1", url.getQueryParameter("advsearch"))
        assertEquals("4", url.getQueryParameter("f_srdd"))
        assertEquals("37", url.getQueryParameter("f_spf"))
        assertEquals("215", url.getQueryParameter("f_spt"))
        sheet.remove(ctx.getString(R.string.filter_categories, 2))
        assertEquals(expected.copy(category = EhUtils.NONE), sheet.selection())
        sheet.remove("≥4★")
        assertEquals(expected.copy(category = EhUtils.NONE, minRating = -1), sheet.selection())
        sheet.remove(ctx.getString(R.string.filter_page_range, "37–215"))
        assertFalse(sheet.selection().hasFilters)
        assertEquals(-1, sheet.selection().advanceSearch)
        assertFalse(sheet.panel.findViewById<View>(R.id.save_preset).isEnabled)
        sheet.remove(ctx.getString(R.string.hide_finished))
        assertFalse(hide.isChecked)
        assertEquals(View.GONE, sheet.selected.visibility)
        // Clearing a group must not discard its custom option from this editing session.
        sheet.panel.findViewById<ChipGroup>(R.id.quick_category).children.first { it.tag == custom.category }.performClick()
        sheet.panel.findViewById<ChipGroup>(R.id.quick_pages).children.first { it.tag == (37 to 215) }.performClick()
        assertEquals(expected.copy(minRating = -1), sheet.selection())
        assertEquals(before, source)
    }

    @Test fun presetCanBeEditedAndReusedWithoutMutatingIt() = inst.runOnMainSync {
        val prefs = ctx.getSharedPreferences("test_only_quick_filter_removal", 0)
        prefs.edit().clear().apply()
        try {
            val presets = FilterPresets(prefs)
            val preset = custom.copy(pageFrom = -1, advanceSearch = AdvanceSearchTable.STO)
            assertTrue(presets.save("custom", preset))
            val source = ListUrlBuilder(mode = ListUrlBuilder.MODE_SUBSCRIPTION).withKeyword("new")
            val sheet = QuickFilters(ContextThemeWrapper(ctx, R.style.AppTheme), source, presets)
            val chip = sheet.panel.findViewById<ChipGroup>(R.id.filter_presets).getChildAt(0)
            chip.performClick()
            sheet.remove(ctx.getString(R.string.filter_page_range, "≤215"))
            sheet.remove(ctx.getString(R.string.filter_torrents))
            assertEquals(source.copy(category = custom.category, minRating = 4, advanceSearch = 0), sheet.selection())
            assertEquals(preset, presets.entries().single().second)
            chip.performClick()
            sheet.remove("≥4★")
            var advanced: ListUrlBuilder? = null
            sheet.onAdvanced = { advanced = it }
            sheet.onApply = { fail("Advanced must not submit a search") }
            sheet.panel.findViewById<View>(R.id.quick_advanced).performClick()
            assertEquals(preset.copy(mode = source.mode, minRating = -1).withKeyword("new"), advanced)
            assertFalse(source.hasFilters)
        } finally {
            prefs.edit().clear().apply()
        }
    }

    @Test fun narrowLayoutHasAccessibleTargetsAndVisibleApply() = inst.runOnMainSync {
        for ((locale, night) in listOf(Locale.US to Configuration.UI_MODE_NIGHT_NO, Locale.CHINA to Configuration.UI_MODE_NIGHT_YES)) {
            val config = Configuration().apply {
                setLocale(locale)
                uiMode = night
                fontScale = 1.4f
            }
            val context = ContextThemeWrapper(ctx.createConfigurationContext(config), R.style.AppTheme)
            val sheet = QuickFilters(context, custom)
            val density = context.resources.displayMetrics.density
            val width = (320 * density).toInt()
            val height = (420 * density).toInt()
            sheet.panel.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
            sheet.panel.layout(0, 0, width, sheet.panel.measuredHeight)
            assertEquals(8, sheet.selected.childCount)
            for (chip in sheet.selected.children.filterIsInstance<Chip>()) {
                assertTrue(chip.isClickable && chip.isFocusable && !chip.isCheckable)
                assertTrue(chip.left >= 0 && chip.right <= sheet.selected.width)
                assertTrue(chip.height >= (48 * density).toInt() && chip.width >= (48 * density).toInt())
                val expected = if (chip.text.toString() == "≥4★") {
                    context.getString(R.string.quick_remove_rating, 4)
                } else {
                    context.getString(R.string.quick_remove_filter, chip.text)
                }
                assertEquals(expected, chip.contentDescription.toString())
            }
            val apply = sheet.panel.findViewById<View>(R.id.quick_apply)
            val footer = apply.parent as View
            assertTrue(footer.top > 0 && footer.bottom <= height && apply.height >= (48 * density).toInt())
        }
    }

    @Test fun cancelAndRevertKeepCursorAndOnlyChangedApplyRefreshes() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("offlineReader") == "1")
        assumeTrue(ctx.getSystemService(ConnectivityManager::class.java).activeNetwork == null)
        val signIn = Settings.needSignIn
        val site = Settings.selectSite
        try {
            Settings.putNeedSignIn(false)
            Settings.putSelectSite(false)
            ActivityScenario.launch(MainActivity::class.java).use { main ->
                main.onActivity { activity ->
                    val scene = activity.supportFragmentManager.fragments.filterIsInstance<GalleryListScene>().single()
                    fun field(name: String) = scene.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(scene)
                    fun query() = field("mUrlBuilder") as ListUrlBuilder
                    fun open(): QuickFilters {
                        scene.onClickRightIcon()
                        return field("filters") as QuickFilters
                    }
                    val helper = field("mHelper") as GalleryInfoContentHelper
                    val task = ContentLayout.ContentHelper::class.java.getDeclaredField("mCurrentTaskId").apply { isAccessible = true }
                    query().mode = ListUrlBuilder.MODE_SUBSCRIPTION
                    query().advanceSearch = AdvanceSearchTable.STO
                    query().minRating = 4
                    scene.onApplySearch("travel")
                    helper.goTo("8321", true)
                    val before = query().copy()
                    assertEquals("8321", before.index)
                    val id = task.getInt(helper)
                    val label = activity.getString(R.string.filter_torrents)
                    open().apply {
                        remove(label)
                        cancel()
                    }
                    assertEquals(before, query())
                    assertEquals(id, task.getInt(helper))
                    open().apply {
                        remove("≥4★")
                        panel.findViewById<ChipGroup>(R.id.quick_rating).children.first { it.tag == 4 }.performClick()
                        panel.findViewById<View>(R.id.quick_apply).performClick()
                    }
                    assertEquals(before, query())
                    assertEquals(id, task.getInt(helper))
                    open().apply {
                        remove(label)
                        assertEquals(id, task.getInt(helper))
                        panel.findViewById<View>(R.id.quick_apply).performClick()
                    }
                    assertEquals(id + 1, task.getInt(helper))
                    assertEquals(before.withKeyword("travel").copy(advanceSearch = 0), query())
                }
            }
        } finally {
            Settings.putNeedSignIn(signIn)
            Settings.putSelectSite(site)
        }
    }
}
