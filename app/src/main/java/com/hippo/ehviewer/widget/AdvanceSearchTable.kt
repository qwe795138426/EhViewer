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
import android.os.Bundle
import android.os.Parcelable
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputLayout
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.util.getParcelableCompat

class AdvanceSearchTable @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val flags: Map<Int, CheckBox>
    private val ratings: ChipGroup
    private val from: EditText
    private val to: EditText
    private val fromField: TextInputLayout
    private val toField: TextInputLayout

    init {
        orientation = VERTICAL
        LayoutInflater.from(context).inflate(R.layout.widget_advance_search_table, this)
        flags = mapOf(
            SH to findViewById<CheckBox>(R.id.search_expunged),
            STO to findViewById<CheckBox>(R.id.search_torrents),
            SFL to findViewById<CheckBox>(R.id.search_ignore_language),
            SFU to findViewById<CheckBox>(R.id.search_ignore_uploader),
            SFT to findViewById<CheckBox>(R.id.search_ignore_tags),
        )
        ratings = findViewById(R.id.search_rating_choices)
        val stars = resources.getStringArray(R.array.search_min_rating)
        for (rating in listOf(-1, 2, 3, 4, 5)) {
            ratings.addView(Chip(context).apply {
                id = View.generateViewId()
                isSaveEnabled = false // The table saves the rating, not the generated ID.
                tag = rating
                if (rating < 0) {
                    setText(R.string.download_all)
                } else {
                    text = "${rating}★"
                    contentDescription = stars[rating - 2]
                }
                preparePanelChoice()
            })
        }
        ratings.check(ratings.getChildAt(0).id)
        fromField = findViewById(R.id.search_from_field)
        toField = findViewById(R.id.search_to_field)
        from = findViewById(R.id.search_page_from)
        to = findViewById(R.id.search_page_to)
        for (input in listOf(from, to)) {
            input.doAfterTextChanged {
                fromField.error = null
                toField.error = null
            }
        }
    }

    var advanceSearch: Int
        get() {
            var mask = 0
            for ((flag, option) in flags) if (option.isChecked) mask = mask or flag
            return mask
        }
        set(value) {
            for ((flag, option) in flags) option.isChecked = value and flag != 0
        }

    var minRating: Int
        get() = ratings.findViewById<Chip>(ratings.checkedChipId).tag as Int
        set(value) {
            val rating = if (value in 2..5) value else -1
            ratings.check(ratings.children.first { it.tag == rating }.id)
        }

    var pageFrom: Int
        get() = from.text.toString().toIntOrNull() ?: -1
        set(value) = from.setText(value.takeIf { it > 0 }?.toString())

    var pageTo: Int
        get() = to.text.toString().toIntOrNull() ?: -1
        set(value) = to.setText(value.takeIf { it > 0 }?.toString())

    internal fun validatePages() {
        val min = pageFrom
        val max = pageTo
        when {
            from.text.isNotEmpty() && min <= 0 -> invalid(fromField, R.string.search_page_invalid)
            to.text.isNotEmpty() && max == -1 -> invalid(toField, R.string.search_page_invalid)
            min > 1000 -> invalid(fromField, R.string.search_sp_err0)
            max != -1 && max < 10 -> invalid(toField, R.string.search_sp_err1)
            min != -1 && max != -1 && max - min < 20 -> invalid(toField, R.string.search_sp_err2)
            min != -1 && max != -1 && min.toFloat() / max > 0.5 -> invalid(toField, R.string.search_sp_err3)
        }
    }

    private fun invalid(field: TextInputLayout, message: Int): Nothing {
        val error = context.getString(message)
        field.error = error
        field.editText?.requestFocus()
        throw EhException(error)
    }

    override fun onSaveInstanceState(): Parcelable {
        val state = Bundle()
        state.putParcelable(STATE_KEY_SUPER, super.onSaveInstanceState())
        state.putInt(STATE_KEY_ADVANCE_SEARCH, advanceSearch)
        state.putInt(STATE_KEY_MIN_RATING, minRating)
        state.putInt(STATE_KEY_PAGE_FROM, pageFrom)
        state.putInt(STATE_KEY_PAGE_TO, pageTo)
        return state
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelableCompat(STATE_KEY_SUPER))
            advanceSearch = state.getInt(STATE_KEY_ADVANCE_SEARCH)
            minRating = state.getInt(STATE_KEY_MIN_RATING)
            pageFrom = state.getInt(STATE_KEY_PAGE_FROM)
            pageTo = state.getInt(STATE_KEY_PAGE_TO)
        } else {
            super.onRestoreInstanceState(state)
        }
    }

    companion object {
        const val SH = 0x1
        const val STO = 0x2
        const val SFL = 0x100
        const val SFU = 0x200
        const val SFT = 0x400
        private const val STATE_KEY_SUPER = "super"
        private const val STATE_KEY_ADVANCE_SEARCH = "advance_search"
        private const val STATE_KEY_MIN_RATING = "min_rating"
        private const val STATE_KEY_PAGE_FROM = "page_from"
        private const val STATE_KEY_PAGE_TO = "page_to"
    }
}
