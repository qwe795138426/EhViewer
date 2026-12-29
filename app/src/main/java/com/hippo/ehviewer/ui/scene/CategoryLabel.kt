package com.hippo.ehviewer.ui.scene

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.hippo.ehviewer.client.EhUtils

// Keep a margin for the card's checked overlay and ripple. Derive the ink from
// the actual swatch, including the fallback used for private and unknown pages.
internal fun TextView.setCategorySwatch(color: Int) {
    val light = ColorUtils.calculateContrast(Color.BLACK, color) >= 5.0
    val ink = if (light) Color.BLACK else Color.WHITE
    val tint = if (light) Color.WHITE else Color.BLACK
    var fill = color
    while (ColorUtils.calculateContrast(ink, fill) < 9.0) {
        fill = ColorUtils.blendARGB(fill, tint, .12f)
    }
    setBackgroundColor(fill)
    setTextColor(ink)
}

internal fun TextView.bindCategoryBadge(category: Int) {
    text = EhUtils.getCategory(category)
    // Keep the label readable on the card, regardless of category brightness.
    // A holder owns its marker; a scroll only changes its tint.
    val dot = compoundDrawablesRelative[0] as? GradientDrawable ?: GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        val size = resources.getDimensionPixelSize(com.hippo.ehviewer.R.dimen.category_dot)
        setSize(size, size)
        setCompoundDrawablesRelativeWithIntrinsicBounds(this, null, null, null)
    }
    dot.setColor(EhUtils.getCategoryColor(category))
}

internal fun TextView.bindDetailCategory(category: Int) {
    text = EhUtils.getCategory(category)
    // The detail chip has a white background in every theme.
    var ink = EhUtils.getCategoryColor(category)
    while (ColorUtils.calculateContrast(ink, Color.WHITE) < 6.5) {
        ink = ColorUtils.blendARGB(ink, Color.BLACK, .12f)
    }
    setTextColor(ink)
}
