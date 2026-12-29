package com.hippo.ehviewer.ui.scene

import android.content.Context
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatTextView

/** Leave room for the stars and status icons even in a narrow column at large font scales. */
class GalleryPageCount(context: Context, attrs: AttributeSet) : AppCompatTextView(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) {
            MeasureSpec.makeMeasureSpec(MeasureSpec.getSize(widthMeasureSpec) / 2, MeasureSpec.AT_MOST)
        } else widthMeasureSpec
        super.onMeasure(width, heightMeasureSpec)
    }
}
