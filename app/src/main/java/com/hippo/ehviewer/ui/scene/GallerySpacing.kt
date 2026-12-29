package com.hippo.ehviewer.ui.scene

import android.content.res.Resources
import androidx.recyclerview.widget.RecyclerView
import com.hippo.ehviewer.R
import rikka.insets.initialPaddingBottom
import rikka.insets.initialPaddingTop
import rikka.insets.setInitialPadding
import rikka.insets.windowInsetsHelper

/** Match the outer card edge to the search bar without changing vertical insets. */
internal fun RecyclerView.alignGalleryEdges(resources: Resources, interval: Int) {
    val searchMargin = resources.getDimensionPixelSize(R.dimen.gallery_search_bar_margin_h)
    val cardMargin = resources.getDimensionPixelSize(R.dimen.book_gutter)
    // MarginItemDecoration contributes half of the interval on each side.
    val side = (searchMargin - cardMargin - interval / 2).coerceAtLeast(0)
    // Downloads attach an inset helper that restores initial padding on dispatch.
    // Preserve its original vertical base instead of storing an already-inset value.
    if (windowInsetsHelper != null) {
        setInitialPadding(side, initialPaddingTop, side, initialPaddingBottom)
    }
    setPadding(side, paddingTop, side, paddingBottom)
}
