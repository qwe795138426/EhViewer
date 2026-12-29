package com.hippo.ehviewer.widget

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Parcelable
import android.util.SparseArray
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.widget.CheckedTextView
import android.widget.EditText
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.tabs.TabLayout
import com.google.android.material.textfield.TextInputLayout
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.client.exception.EhException
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class SearchFormTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val draft = ListUrlBuilder(mode = ListUrlBuilder.MODE_SUBSCRIPTION, category = EhUtils.MANGA,
        advanceSearch = AdvanceSearchTable.STO or AdvanceSearchTable.SFU, minRating = 4, pageTo = 80)

    private fun context(locale: Locale = Locale.US, themeName: String = "light") =
        ContextThemeWrapper(inst.targetContext, R.style.AppTheme).apply {
            applyOverrideConfiguration(Configuration().apply {
                setLocale(locale)
                screenWidthDp = 320
                smallestScreenWidthDp = 320
                fontScale = 1.4f
                uiMode = if (themeName == "light") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
            })
            if (themeName == "black") theme.applyStyle(R.style.ThemeOverlay_Black, true)
        }

    private fun layout(context: Context, image: Boolean = false): SearchLayout {
        val density = context.resources.displayMetrics.density
        fun exact(dp: Int) = View.MeasureSpec.makeMeasureSpec((dp * density).toInt(), View.MeasureSpec.EXACTLY)
        return SearchLayout(context).apply {
            id = R.id.search_layout
            itemAnimator = null
            if (image) setSearchMode(SearchLayout.SEARCH_MODE_IMAGE) else editFilters(draft)
            measure(exact(320), exact(2400))
            layout(0, 0, measuredWidth, measuredHeight)
        }
    }

    @Test fun inclusionMaskAndLongPress() = inst.runOnMainSync {
        val table = CategoryTable(context())
        val choices = table.children.filterIsInstance<CheckedTextView>().toList()
        assertEquals(10, choices.size)
        assertEquals(EhUtils.ALL_CATEGORY, table.category)
        for (mask in 0..EhUtils.ALL_CATEGORY) {
            table.category = mask
            assertEquals(mask, table.category)
        }
        val manga = choices.single { it.text.toString() == table.context.getString(R.string.manga) }
        assertTrue(manga.performLongClick())
        assertEquals(EhUtils.MANGA, table.category)
        assertTrue(manga.performClick())
        assertEquals(0, table.category)
        assertTrue(manga.performLongClick())
        assertEquals(EhUtils.ALL_CATEGORY xor EhUtils.MANGA, table.category)
        table.category = EhUtils.NONE
        assertTrue(choices.all { it.isChecked })
    }

    @Test fun advancedDraftSurvivesToggleModeAndRestore() = inst.runOnMainSync {
        val ctx = context()
        val before = draft.copy()
        val editor = layout(ctx)
        val toggle = editor.findViewById<MaterialSwitch>(R.id.search_enable_advance)
        val result = ListUrlBuilder()
        toggle.performClick()
        editor.formatListUrlBuilder(result, null)
        assertEquals(draft.copy(advanceSearch = -1, minRating = -1, pageTo = -1), result)
        toggle.performClick()
        editor.setSearchMode(SearchLayout.SEARCH_MODE_IMAGE)
        val saved = SparseArray<Parcelable>()
        editor.saveHierarchyState(saved)
        val restored = SearchLayout(ctx).apply { id = R.id.search_layout }
        restored.restoreHierarchyState(saved)
        try {
            restored.formatListUrlBuilder(result, null)
            fail("Image search must require an image")
        } catch (e: EhException) {
            assertEquals(ctx.getString(R.string.select_image_first), e.message)
        }
        restored.setSearchMode(SearchLayout.SEARCH_MODE_NORMAL)
        restored.formatListUrlBuilder(result, null)
        assertEquals(before, result)
        for ((id, mode) in listOf(R.id.search_specify_tag to ListUrlBuilder.MODE_TAG,
            R.id.search_specify_uploader to ListUrlBuilder.MODE_UPLOADER, R.id.search_normal_search to ListUrlBuilder.MODE_NORMAL)) {
            restored.setNormalSearchMode(id)
            restored.formatListUrlBuilder(result, "test")
            assertEquals(mode, result.mode)
        }
        assertEquals(before, draft)
    }

    @Test fun ratingAndPageInput() = inst.runOnMainSync {
        val editor = layout(context())
        val result = ListUrlBuilder()
        for ((id, flag) in listOf(R.id.search_expunged to AdvanceSearchTable.SH, R.id.search_torrents to AdvanceSearchTable.STO,
            R.id.search_ignore_language to AdvanceSearchTable.SFL, R.id.search_ignore_uploader to AdvanceSearchTable.SFU,
            R.id.search_ignore_tags to AdvanceSearchTable.SFT)) {
            val option = editor.findViewById<View>(id)
            option.performClick()
            editor.formatListUrlBuilder(result, null)
            assertEquals(draft.advanceSearch xor flag, result.advanceSearch)
            option.performClick()
        }
        val ratings = editor.findViewById<ChipGroup>(R.id.search_rating_choices)
        assertEquals(5, ratings.childCount)
        for (chip in ratings.children.filterIsInstance<Chip>()) {
            chip.performClick()
            editor.formatListUrlBuilder(result, null)
            assertEquals(chip.tag, result.minRating)
            assertEquals(1, ratings.checkedChipIds.size)
        }
        val from = editor.findViewById<EditText>(R.id.search_page_from)
        val to = editor.findViewById<EditText>(R.id.search_page_to)
        assertEquals(to.id, from.nextFocusForwardId)
        fun expectError(min: String, max: String, field: Int, message: Int) {
            from.setText(min)
            to.setText(max)
            try {
                editor.formatListUrlBuilder(result, null)
                fail("Invalid range $min..$max")
            } catch (e: EhException) {
                assertEquals(editor.context.getString(message), e.message)
                assertEquals(e.message, editor.findViewById<TextInputLayout>(field).error.toString())
            }
        }
        expectError("1001", "", R.id.search_from_field, R.string.search_sp_err0)
        expectError("", "9", R.id.search_to_field, R.string.search_sp_err1)
        expectError("10", "25", R.id.search_to_field, R.string.search_sp_err2)
        expectError("50", "90", R.id.search_to_field, R.string.search_sp_err3)
        expectError("", "99999999999", R.id.search_to_field, R.string.search_page_invalid)
        for ((min, max) in listOf("" to "80", "55" to "", "40" to "80", "" to "")) {
            from.setText(min)
            to.setText(max)
            editor.formatListUrlBuilder(result, null)
            assertEquals(min.toIntOrNull() ?: -1, result.pageFrom)
            assertEquals(max.toIntOrNull() ?: -1, result.pageTo)
            assertNull(editor.findViewById<TextInputLayout>(R.id.search_from_field).error)
            assertNull(editor.findViewById<TextInputLayout>(R.id.search_to_field).error)
        }
    }

    @Test fun narrowLargeTextForms() = inst.runOnMainSync {
        for (locale in listOf(Locale.US, Locale.CHINA)) for (theme in listOf("light", "dark", "black")) {
            val ctx = context(locale, theme)
            val density = ctx.resources.displayMetrics.density
            val min = (48 * density).toInt()
            for (image in listOf(false, true)) {
                val editor = layout(ctx, image)
                val name = "search-form-${locale.language}-$theme-${if (image) "image" else "advanced"}"
                val action = editor.findViewById<TabLayout>(R.id.action)
                assertEquals(action, editor.getChildAt(0))
                assertEquals(if (image) 1 else 0, action.selectedTabPosition)
                val ids = if (image) listOf(R.id.select_image) else listOf(R.id.normal_search_mode_help,
                    R.id.search_normal_search, R.id.search_subscription_search, R.id.search_specify_uploader,
                    R.id.search_specify_tag, R.id.search_enable_advance, R.id.search_page_from, R.id.search_page_to,
                    R.id.search_expunged, R.id.search_torrents, R.id.search_ignore_language, R.id.search_ignore_uploader,
                    R.id.search_ignore_tags)
                val targets = ids.map { editor.findViewById<View>(it) } + editor.descendants.filterIsInstance<Chip>().toList()
                assertEquals(ids.size + if (image) 0 else 5, targets.size)
                for (view in targets) {
                    assertTrue("$name $view", minOf(view.width, view.height) >= min)
                    assertTrue("$name $view", view.left >= 0 && view.right <= (view.parent as View).width)
                    if (view is TextView) {
                        assertTrue("$name ${view.text}", (0 until view.lineCount).all { view.layout.getEllipsisCount(it) == 0 })
                    }
                }
                val height = editor.children.maxOf { it.bottom } + (12 * density).toInt()
                val bitmap = Bitmap.createBitmap(editor.width, height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                val bg = TypedValue()
                ctx.theme.resolveAttribute(android.R.attr.colorBackground, bg, true)
                canvas.drawColor(bg.data)
                editor.draw(canvas)
                File(ctx.cacheDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
    }
}
