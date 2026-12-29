package com.hippo.ehviewer.ui.scene

import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Checkable
import android.widget.CheckedTextView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import androidx.core.view.children
import androidx.core.view.descendants
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.widget.CategoryTable
import com.hippo.ehviewer.widget.QuickFilters
import com.hippo.ehviewer.widget.SimpleRatingView
import java.io.File
import java.util.Locale
import org.junit.Test

class CategoryContrastTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext
    private val types = listOf(EhUtils.DOUJINSHI, EhUtils.MANGA, EhUtils.ARTIST_CG, EhUtils.GAME_CG,
        EhUtils.WESTERN, EhUtils.NON_H, EhUtils.IMAGE_SET, EhUtils.COSPLAY, EhUtils.ASIAN_PORN,
        EhUtils.MISC, EhUtils.PRIVATE, EhUtils.UNKNOWN)
    private val results = mutableListOf("locale,theme,page,category,state,fg,bg,ratio,width,height,ellipsized")
    private val failures = mutableListOf<String>()

    @Test fun renderedLabels() {
        val previous = AppCompatDelegate.getDefaultNightMode()
        try {
            for (night in listOf(false, true)) {
                // The bottom sheet applies AppCompat's mode on creation. Keep it in sync
                // with the fixture instead of letting it reset the shared resources.
                inst.runOnMainSync {
                    AppCompatDelegate.setDefaultNightMode(
                        if (night) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO,
                    )
                }
                for (locale in listOf("en", "zh-CN")) for (theme in if (night) listOf("dark", "black") else listOf("light")) {
                    inst.runOnMainSync {
                        val context = themedContext(locale, night)
                        if (theme == "black") context.theme.applyStyle(R.style.ThemeOverlay_Black, true)
                        render(locale, theme, context)
                    }
                }
            }
        } finally {
            inst.runOnMainSync { AppCompatDelegate.setDefaultNightMode(previous) }
        }
        File(ctx.cacheDir, "labels.csv").writeText(results.joinToString("\n", postfix = "\n"))
        Log.i("Surface", "labels=${results.size - 1} failures=${failures.size}")
        check(failures.isEmpty()) { failures.take(6).joinToString("\n") }
    }

    private fun themedContext(locale: String, night: Boolean) = ContextThemeWrapper(ctx, R.style.AppTheme).apply {
        applyOverrideConfiguration(Configuration().apply {
            setLocale(Locale.forLanguageTag(locale))
            fontScale = 1.4f
            uiMode = if (night) Configuration.UI_MODE_NIGHT_YES else Configuration.UI_MODE_NIGHT_NO
        })
    }

    private fun render(locale: String, theme: String, context: ContextThemeWrapper) {
        val expected = if (theme == "light") Configuration.UI_MODE_NIGHT_NO else Configuration.UI_MODE_NIGHT_YES
        check(context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == expected) {
            "Unexpected resources for $locale/$theme: ${context.resources.configuration}"
        }
        val density = context.resources.displayMetrics.density
        val width = (320 * density).toInt()
        val inflater = LayoutInflater.from(context)
        val surface = context.getColor(if (theme == "black") R.color.content_black else R.color.content)
        val atlas = Bitmap.createBitmap(4 * 250, 97 * 74, Bitmap.Config.ARGB_8888)
        val preview = Canvas(atlas)
        preview.drawColor(surface)
        var row = 0
        fun layout(view: View, w: Int) {
            view.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
            view.layout(0, 0, w, view.measuredHeight)
        }
        fun probe(page: String, category: String, parent: ViewGroup, text: TextView, target: View, w: Int) {
            for ((col, state) in listOf("normal", "pressed", "selected", "selected-pressed").withIndex()) {
                target.isActivated = col >= 2
                target.isSelected = col >= 2
                if (target is Checkable) target.isChecked = col >= 2
                target.isPressed = col % 2 == 1
                layout(parent, w)
                target.drawableHotspotChanged(target.width / 2f, target.height / 2f)
                target.jumpDrawablesToCurrentState()
                val box = Rect(0, 0, text.width, text.height)
                parent.offsetDescendantRectToMyCoords(text, box)
                val bitmap = Bitmap.createBitmap(text.width, text.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                canvas.translate(-box.left.toFloat(), -box.top.toFloat())
                fun pixels(): IntArray {
                    canvas.drawColor(surface)
                    parent.draw(canvas)
                    return IntArray(text.width * text.height).also { bitmap.getPixels(it, 0, text.width, 0, 0, text.width, text.height) }
                }
                val colors = text.textColors
                text.setTextColor(Color.TRANSPARENT)
                val base = pixels()
                text.setTextColor(colors)
                val actual = pixels()
                // Only pixels changed by the glyphs. Record the strongest solid stroke and its own backdrop.
                var best = 0
                var max = 0
                for (i in actual.indices) {
                    val a = actual[i]
                    val b = base[i]
                    val diff = kotlin.math.abs(Color.red(a) - Color.red(b)) + kotlin.math.abs(Color.green(a) - Color.green(b)) +
                        kotlin.math.abs(Color.blue(a) - Color.blue(b))
                    if (diff > max) { max = diff; best = i }
                }
                val contrast = ColorUtils.calculateContrast(actual[best], base[best])
                val clipped = (0 until text.lineCount).any { text.layout.getEllipsisCount(it) > 0 }
                if (page == "advanced") {
                    check(!text.paint.isStrikeThruText && text.lineCount == 1)
                    check(text.compoundDrawablesRelative[0] != null && text.compoundDrawablesRelative[2] != null)
                    check(text.createAccessibilityNodeInfo().isChecked == (col >= 2))
                }
                val line = String.format(Locale.ROOT, "%s,%s,%s,%s,%s,%08x,%08x,%.3f,%d,%d,%b", locale, theme,
                    page, category, state, actual[best], base[best], contrast, text.width, text.height, clipped)
                results.add(line)
                if (contrast < 4.5 || clipped || target.isClickable && minOf(target.width, target.height) < 48 * density) failures.add(line)
                val scale = minOf(246f / text.width, 70f / text.height, 1f)
                preview.drawBitmap(bitmap, null, Rect(250 * col, row * 74, 250 * col + (text.width * scale).toInt(),
                    row * 74 + (text.height * scale).toInt()), null)
                bitmap.recycle()
            }
            row++
        }
        val sample = inflater.inflate(R.layout.item_gallery_list_thumb_height, null)
        layout(sample, width)
        for (page in listOf("grid", "list", "favorite-grid", "favorite-list", "history", "download", "detail")) {
            val grid = page.endsWith("grid")
            val resource = when {
                grid -> R.layout.item_gallery_grid
                page == "download" -> R.layout.item_download
                page == "detail" -> R.layout.gallery_detail_header
                page == "history" -> R.layout.item_history
                else -> R.layout.item_gallery_list
            }
            val parent = inflater.inflate(resource, null) as ViewGroup
            val category = parent.findViewById<TextView>(R.id.category)
            val target = if (page == "detail") category else parent.findViewById<View>(R.id.card) ?: parent
            if (page == "detail") category.isClickable = true
            if (!grid && page != "detail") {
                parent.findViewById<View>(R.id.thumb).layoutParams.apply {
                    height = sample.height
                    this.width = sample.height * 2 / 3
                }
            }
            parent.findViewById<TextView>(R.id.title).text = "Test / 海边列车"
            parent.findViewById<TextView>(R.id.uploader).text = "Studio"
            parent.findViewById<TextView>(R.id.posted)?.text = "2026-08-17"
            parent.findViewById<SimpleRatingView>(R.id.rating)?.rating = 4.5f
            for (type in types) {
                when (page) {
                    "detail" -> category.bindDetailCategory(type)
                    else -> category.bindCategoryBadge(type)
                }
                probe(page, EhUtils.getCategory(type), parent, category, target, if (grid) width / 2 else width)
            }
        }
        val table = CategoryTable(context)
        val options = table.descendants.filterIsInstance<CheckedTextView>().toList()
        check(options.size == 10)
        options.forEachIndexed { i, option ->
            table.category = 0
            check(option.performClick() && table.category == types[i])
            probe("advanced", EhUtils.getCategory(types[i]), table, option, option, width - (48 * density).toInt())
        }
        val chips = QuickFilters(context, ListUrlBuilder()).panel.findViewById<ChipGroup>(R.id.quick_category)
        chips.setOnCheckedStateChangeListener(null)
        chips.isSelectionRequired = false
        chips.children.filterIsInstance<Chip>().forEach { chip ->
            probe("quick", if (chip.tag == EhUtils.NONE) "all" else EhUtils.getCategory(chip.tag as Int), chips, chip, chip, width)
        }
        File(ctx.cacheDir, "labels-$locale-$theme.png").outputStream().use { atlas.compress(Bitmap.CompressFormat.PNG, 100, it) }
        atlas.recycle()
    }
}
