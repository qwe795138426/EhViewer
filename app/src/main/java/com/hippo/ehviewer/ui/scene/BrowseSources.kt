package com.hippo.ehviewer.ui.scene

import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.TextView
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.ListUrlBuilder
import com.hippo.ehviewer.widget.SearchBar

/** Shortcuts to the existing drawer destinations, not a second query or pager. */
internal class BrowseSources(
    bar: SearchBar,
    navigate: (Int) -> Unit,
    openSaved: () -> Unit,
) {
    private val row = bar.findViewById<View>(R.id.browse_sources)
    private val scroll = bar.findViewById<HorizontalScrollView>(R.id.source_scroll)
    private val saved = bar.findViewById<ImageButton>(R.id.open_saved)
    private val tabs = mapOf(
        R.id.nav_homepage to bar.findViewById<TextView>(R.id.source_latest),
        R.id.nav_subscription to bar.findViewById(R.id.source_follow),
        R.id.nav_whats_hot to bar.findViewById(R.id.source_popular),
        R.id.nav_toplist to bar.findViewById(R.id.source_rank),
    )

    init {
        tabs.forEach { (destination, tab) ->
            tab.setOnClickListener { if (!it.isSelected) navigate(destination) }
        }
        saved.setOnClickListener { openSaved() }
    }

    fun bind(destination: Int, normal: Boolean) {
        row.isVisible = normal && destination in tabs
        if (!row.isVisible) return
        tabs.forEach { (id, tab) -> tab.isSelected = id == destination }
        val active = tabs.getValue(destination)
        scroll.doOnLayout {
            if (active.left < scroll.scrollX) scroll.scrollTo(active.left, 0)
            if (active.right > scroll.scrollX + scroll.width) scroll.scrollTo(active.right - scroll.width, 0)
        }
        val ranking = destination == R.id.nav_toplist
        saved.setImageResource(if (ranking) R.drawable.ic_baseline_format_list_numbered_24 else R.drawable.browse_saved)
        saved.contentDescription = saved.context.getString(if (ranking) R.string.toplist else R.string.quick_search)
        TooltipCompat.setTooltipText(saved, saved.contentDescription)
    }
}

internal val ListUrlBuilder.sourceDestination: Int
    get() = when (mode) {
        ListUrlBuilder.MODE_NORMAL -> if (keyword.isNullOrBlank() && !hasFilters && hash == null) R.id.nav_homepage else 0
        ListUrlBuilder.MODE_SUBSCRIPTION -> if (keyword.isNullOrBlank() && !hasFilters) R.id.nav_subscription else 0
        ListUrlBuilder.MODE_WHATS_HOT -> R.id.nav_whats_hot
        ListUrlBuilder.MODE_TOPLIST -> R.id.nav_toplist
        else -> 0
    }
