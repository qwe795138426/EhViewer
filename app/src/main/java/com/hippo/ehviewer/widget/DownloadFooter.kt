package com.hippo.ehviewer.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import com.hippo.ehviewer.R
import kotlin.math.roundToInt

/** A column can be much narrower than the window when using large covers on a tablet. */
class DownloadFooter(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    private val controlWidth = (48 * resources.displayMetrics.density).roundToInt()
    private val ratingWidth = 5 * resources.getDimensionPixelOffset(R.dimen.rating_size) +
        4 * resources.getDimensionPixelOffset(R.dimen.rating_interval)

    private lateinit var handle: View

    override fun onFinishInflate() {
        super.onFinishInflate()
        handle = findViewById(R.id.move)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val available = MeasureSpec.getSize(widthMeasureSpec)
        val controls = if (handle.visibility == GONE) 1 else 2
        val stack = MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED &&
            available < ratingWidth + controls * controlWidth
        val direction = if (stack) VERTICAL else HORIZONTAL
        if (orientation != direction) {
            orientation = direction
            val meta = getChildAt(0).layoutParams as LayoutParams
            meta.width = if (stack) LayoutParams.MATCH_PARENT else 0
            meta.weight = if (stack) 0f else 1f
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}
