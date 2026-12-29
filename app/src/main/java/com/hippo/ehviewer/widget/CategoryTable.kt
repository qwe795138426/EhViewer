/*
 * Copyright (C) 2015 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hippo.ehviewer.widget

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.widget.CheckedTextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.util.getParcelableCompat
import com.hippo.widget.SimpleGridLayout

class CategoryTable @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : SimpleGridLayout(context, attrs) {
    private val spacing = resources.getDimensionPixelSize(R.dimen.search_choice_gap)
    private val options = linkedMapOf<Int, CheckedTextView>()

    init {
        setItemMargin(spacing)
        val inflater = LayoutInflater.from(context)
        val dotSize = resources.getDimensionPixelSize(R.dimen.search_category_dot)
        for ((type, label) in categories) {
            val option = inflater.inflate(R.layout.widget_category_table, this, false) as CheckedTextView
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setSize(dotSize, dotSize)
                setColor(EhUtils.getCategoryColor(type))
            }
            option.setText(label)
            option.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, context.getDrawable(R.drawable.search_category_check), null)
            option.setOnClickListener { option.toggle() }
            option.setOnLongClickListener {
                for (other in options.values) {
                    if (other !== option) other.isChecked = !option.isChecked
                }
                true
            }
            ViewCompat.replaceAccessibilityAction(
                option, AccessibilityActionCompat.ACTION_LONG_CLICK, context.getString(R.string.category_invert_others),
            ) { view, _ -> view.performLongClick() }
            options[type] = option
            addView(option)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val half = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight - spacing) / 2
        val fits = options.values.all {
            it.paint.measureText(it.text.toString()) + it.compoundPaddingLeft + it.compoundPaddingRight <= half
        }
        setColumnCount(if (fits) 2 else 1)
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    // The form stores included categories. Only ListUrlBuilder inverts them for f_cats.
    var category: Int
        get() {
            var mask = 0
            for ((type, option) in options) if (option.isChecked) mask = mask or type
            return mask
        }
        set(value) {
            for ((type, option) in options) option.isChecked = value and type != 0
        }

    override fun onSaveInstanceState(): Parcelable {
        val bundle = Bundle()
        bundle.putParcelable(STATE_KEY_SUPER, super.onSaveInstanceState())
        bundle.putInt(STATE_KEY_CATEGORY, category)
        return bundle
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelableCompat(STATE_KEY_SUPER))
            category = state.getInt(STATE_KEY_CATEGORY)
        }
    }

    companion object {
        private val categories = listOf(
            EhUtils.DOUJINSHI to R.string.doujinshi,
            EhUtils.MANGA to R.string.manga,
            EhUtils.ARTIST_CG to R.string.artist_cg,
            EhUtils.GAME_CG to R.string.game_cg,
            EhUtils.WESTERN to R.string.western,
            EhUtils.NON_H to R.string.non_h,
            EhUtils.IMAGE_SET to R.string.image_set,
            EhUtils.COSPLAY to R.string.cosplay,
            EhUtils.ASIAN_PORN to R.string.asian_porn,
            EhUtils.MISC to R.string.misc,
        )
        private const val STATE_KEY_SUPER = "super"
        private const val STATE_KEY_CATEGORY = "category"
    }
}
