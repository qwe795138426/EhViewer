package com.hippo.ehviewer.ui

import android.view.View
import androidx.core.widget.NestedScrollView
import com.google.android.material.tabs.TabLayout
import androidx.core.view.isVisible
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.hippo.ehviewer.DoublePageMode
import com.hippo.ehviewer.R
import com.hippo.ehviewer.widget.preparePanelChoice
import com.hippo.glgallery.GalleryView

internal class ReaderLayoutChoices(view: View, initialDirection: Int, initialDouble: Int) {
    private val directions = view.findViewById<ChipGroup>(R.id.reading_direction)
    private val spreads = view.findViewById<ChipGroup>(R.id.double_page)
    val direction get() = directions.indexOfChild(directions.findViewById(directions.checkedChipId))
    val doublePage get() = spreads.indexOfChild(spreads.findViewById(spreads.checkedChipId))
    var changed: () -> Unit = {}

    init {
        directions.populate(
            GalleryView.sanitizeLayoutMode(initialDirection), R.array.reading_direction_entries,
            R.string.reader_ltr, R.string.reader_rtl, R.string.reader_scroll,
        )
        spreads.populate(
            DoublePageMode.sanitize(initialDouble), R.array.double_page_entries,
            R.string.settings_read_double_page_never, R.string.settings_read_double_page_always, R.string.reader_landscape,
        )
        val options = view.findViewById<View>(R.id.double_options)
        options.isVisible = direction != GalleryView.LAYOUT_TOP_TO_BOTTOM
        directions.setOnCheckedStateChangeListener { _, _ ->
            options.isVisible = direction != GalleryView.LAYOUT_TOP_TO_BOTTOM
            changed()
        }
        spreads.setOnCheckedStateChangeListener { _, _ -> changed() }
        val tabs = view.findViewById<TabLayout>(R.id.reader_sections)
        val pages = listOf(R.id.reader_layout_scroll, R.id.reader_screen_scroll, R.id.reader_turn_scroll)
            .map { view.findViewById<NestedScrollView>(it) }
        for (label in listOf(R.string.reader_tab_pages, R.string.reader_tab_screen, R.string.reader_tab_turns)) {
            tabs.addTab(tabs.newTab().setText(label))
        }
        tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                pages.forEachIndexed { index, page -> page.isVisible = index == tab.position }
            }

            override fun onTabReselected(tab: TabLayout.Tab) = pages[tab.position].smoothScrollTo(0, 0)
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
        })
    }

    private fun ChipGroup.populate(selected: Int, entries: Int, vararg labels: Int) {
        isSingleSelection = true
        isSelectionRequired = true
        chipSpacingHorizontal = (4 * resources.displayMetrics.density).toInt()
        chipSpacingVertical = 0
        val names = resources.getStringArray(entries)
        labels.forEachIndexed { index, label ->
            val chip = Chip(context).apply {
                id = View.generateViewId()
                setText(label)
                contentDescription = names[index]
                textSize = 13f
                chipStartPadding = 4 * resources.displayMetrics.density
                chipEndPadding = chipStartPadding
                textStartPadding = chipStartPadding
                textEndPadding = chipStartPadding
                preparePanelChoice()
            }
            addView(chip)
            if (index == selected) check(chip.id)
        }
    }
}
