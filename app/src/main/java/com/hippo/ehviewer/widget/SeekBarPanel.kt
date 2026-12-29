/*
 * Copyright 2016 Hippo Seven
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

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.hippo.ehviewer.R

class SeekBarPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0,
) : LinearLayout(
    context,
    attrs,
    defStyle,
) {
    private lateinit var actions: View
    private lateinit var preview: TextView
    private var fingerX = 0f

    @SuppressLint("ClickableViewAccessibility")
    override fun onFinishInflate() {
        super.onFinishInflate()
        actions = findViewById(R.id.reader_actions)
        preview = findViewById(R.id.reader_seek_preview)
        findViewById<ReversibleSeekBar>(R.id.seek_bar).setOnTouchListener { bar, event ->
            // Both rows share a left edge. Keep the physical coordinate before RTL mirroring,
            // including moves between discrete page ticks (or within a one-page book).
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_MOVE) {
                fingerX = bar.left + event.x
                positionPreview()
            }
            false
        }
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        positionPreview()
    }

    private fun positionPreview() {
        if (preview.visibility == VISIBLE) {
            val maxLeft = (actions.width - preview.width).coerceAtLeast(0).toFloat()
            preview.x = (fingerX - preview.width / 2f).coerceIn(0f, maxLeft)
        }
    }

    @SuppressLint("SetTextI18n")
    fun showPreview(target: Int, current: Int, total: Int) {
        if (target !in 0 until total || current !in 0 until total) return
        val delta = target - current
        val span = when {
            delta > 0 -> "+$delta"
            delta < 0 -> "−${-delta}"
            else -> "±0"
        }
        val page = target + 1
        preview.text = "$page/$total  ·  ${page * 100L / total}%  ·  $span"
        actions.visibility = INVISIBLE
        preview.visibility = VISIBLE
    }

    fun hidePreview() {
        preview.visibility = GONE
        actions.visibility = VISIBLE
    }

    init {
        val initialLeft = paddingLeft
        val initialTop = paddingTop
        val initialRight = paddingRight
        val initialBottom = paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val navigationBars = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            view.setPadding(
                initialLeft + navigationBars.left,
                initialTop,
                initialRight + navigationBars.right,
                initialBottom + navigationBars.bottom,
            )
            insets
        }
    }
}
