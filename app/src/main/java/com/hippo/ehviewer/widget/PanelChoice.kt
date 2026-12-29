package com.hippo.ehviewer.widget

import android.view.View
import com.google.android.material.chip.Chip
import com.hippo.ehviewer.R

/** Apply after assigning the label, before adding the chip to a single-choice group. */
internal fun Chip.preparePanelChoice() {
    isCheckable = true
    isCheckedIconVisible = true
    setEnsureMinTouchTargetSize(true)
    shapeAppearanceModel = shapeAppearanceModel.withCornerSize(resources.getDimension(R.dimen.surface_radius))
    setChipBackgroundColorResource(R.color.quick_choice)
    setTextColor(context.getColorStateList(R.color.quick_choice_text))
    setCheckedIconTintResource(android.R.color.white)
    // Reserve space for the tick so toggling a choice doesn't reflow the group.
    isChecked = true
    measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
    minWidth = measuredWidth
    isChecked = false
}
