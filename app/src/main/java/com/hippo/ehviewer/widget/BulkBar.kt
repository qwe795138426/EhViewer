package com.hippo.ehviewer.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.isVisible
import com.hippo.easyrecyclerview.EasyRecyclerView
import com.hippo.ehviewer.R
import com.hippo.widget.SimpleGridLayout

/** A sibling of the list, not a layer covering its last few rows. */
class BulkBar(context: Context, attrs: AttributeSet) : ScrollView(context, attrs) {
    private val count: TextView by lazy { findViewById(R.id.bulk_count) }
    private var pending = false
    private var selected = 0
    private val displayCount = Runnable {
        pending = false
        count.text = resources.getString(R.string.bulk_selected, selected)
    }

    fun bind(list: EasyRecyclerView, downloads: Boolean, execute: (Int) -> Unit) {
        findViewById<View>(R.id.bulk_cancel).setOnClickListener { list.outOfCustomChoiceMode() }
        findViewById<View>(R.id.bulk_all).setOnClickListener {
            if (list.isInCustomChoice) list.checkAll()
        }
        val options = mapOf(
            R.id.bulk_start to R.drawable.v_play_x24,
            R.id.bulk_pause to R.drawable.v_pause_x24,
            R.id.bulk_pin to R.drawable.v_pin_top_24,
            R.id.bulk_download to R.drawable.v_download_x24,
            R.id.bulk_move to R.drawable.v_folder_move_x24,
            R.id.bulk_remove to R.drawable.v_delete_x24,
        )
        for ((id, icon) in options) {
            val action = findViewById<TextView>(id)
            action.isVisible = when (id) {
                R.id.bulk_download -> !downloads
                R.id.bulk_move, R.id.bulk_remove -> true
                else -> downloads
            }
            if (!action.isVisible) continue
            val image = context.getDrawable(icon)!!.mutate().apply { setTint(action.currentTextColor) }
            action.setCompoundDrawablesRelativeWithIntrinsicBounds(null, image, null, null)
            action.setOnClickListener {
                if (isShown && list.isInCustomChoice && list.checkedItemCount > 0) execute(id)
            }
        }
    }

    fun show(size: Int) {
        isVisible = true
        scrollTo(0, 0)
        update(size)
    }

    fun hide() {
        removeCallbacks(displayCount)
        pending = false
        isVisible = false
    }

    // checkAll emits one callback per row. Avoid formatting and announcing every intermediate count.
    fun update(size: Int) {
        selected = size
        if (!pending) {
            pending = true
            postOnAnimation(displayCount)
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val limit = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(heightMeasureSpec) / 2, MeasureSpec.AT_MOST)
        } else heightMeasureSpec
        super.onMeasure(widthMeasureSpec, limit)
    }
}

/** Five downloads actions normally fit one row. Use two rows rather than truncate labels. */
class BulkActions(context: Context, attrs: AttributeSet) : SimpleGridLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val options = children.filterIsInstance<TextView>().filter { it.isVisible }.toList()
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val columns = options.size.coerceAtLeast(1)
        val fits = options.all {
            maxOf(it.minWidth.toFloat(), it.paint.measureText(it.text.toString()) + it.paddingLeft + it.paddingRight) <= width / columns
        }
        setColumnCount(if (fits) columns else minOf(columns, 3))
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
