package com.hippo.ehviewer.widget

import android.content.Context
import android.content.DialogInterface
import android.text.InputFilter
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.core.view.isVisible
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.hippo.app.EditTextDialogBuilder
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.EhUtils
import com.hippo.ehviewer.client.data.ListUrlBuilder

private val advancedOptions = listOf(
    AdvanceSearchTable.SH to R.string.filter_expunged,
    AdvanceSearchTable.STO to R.string.filter_torrents,
)
private val ignoredFilters = listOf(
    AdvanceSearchTable.SFL to R.string.search_sfl,
    AdvanceSearchTable.SFU to R.string.search_sfu,
    AdvanceSearchTable.SFT to R.string.search_sft,
)

private fun ListUrlBuilder.categoryLabel(context: Context): String? {
    if (category == EhUtils.NONE || category == EhUtils.ALL_CATEGORY) return null
    val count = Integer.bitCount(category and EhUtils.ALL_CATEGORY)
    return when {
        count != 1 -> context.getString(R.string.filter_categories, count)
        category == EhUtils.MANGA -> context.getString(R.string.quick_manga)
        category == EhUtils.DOUJINSHI -> context.getString(R.string.quick_doujinshi)
        else -> EhUtils.getCategory(category)
    }
}

private fun ListUrlBuilder.pageRange(): String? = when {
    pageFrom <= 0 && pageTo <= 0 -> null
    pageFrom <= 0 -> "≤$pageTo"
    pageTo <= 0 -> "≥$pageFrom"
    else -> "$pageFrom–$pageTo"
}

internal fun ListUrlBuilder.filterSummary(context: Context): String {
    if (!hasFilters) return ""
    val parts = mutableListOf<String>()
    categoryLabel(context)?.let { parts += it }
    if (minRating > 0) parts += "≥$minRating★"
    pageRange()?.let { parts += context.getString(R.string.filter_page_range, it) }
    if (advanceSearch > 0) {
        for ((flag, label) in advancedOptions) {
            if (advanceSearch and flag != 0) parts += context.getString(label)
        }
        val disabled = ignoredFilters.filter { advanceSearch and it.first != 0 }
            .joinToString("/") { context.getString(it.second) }
        if (disabled.isNotEmpty()) parts += context.getString(R.string.filter_ignore, disabled)
    }
    return parts.joinToString(" · ")
}

internal class QuickFilters(
    context: Context,
    private val source: ListUrlBuilder,
    private val presets: FilterPresets = FilterPresets(context.getSharedPreferences("filter_presets", Context.MODE_PRIVATE)),
) : BottomSheetDialog(context) {
    val panel: View = LayoutInflater.from(this.context).inflate(R.layout.sheet_quick_filters, null)
    var onApply: (ListUrlBuilder) -> Unit = {}
    var onAdvanced: (ListUrlBuilder) -> Unit = {}
    private val categories = panel.findViewById<ChipGroup>(R.id.quick_category)
    private val ratings = panel.findViewById<ChipGroup>(R.id.quick_rating)
    private val pages = panel.findViewById<ChipGroup>(R.id.quick_pages)
    private val selectedFilters = panel.findViewById<ChipGroup>(R.id.quick_selected_filters)
    private val hideFinished = panel.findViewById<CheckBox>(R.id.hide_finished)
    private val save = panel.findViewById<View>(R.id.save_preset)
    private var draft = source
    private var editing: AlertDialog? = null

    init {
        setContentView(panel)
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
        render(source)
        showPresets()
        save.setOnClickListener { savePreset() }
        val keyword = source.keyword
        panel.findViewById<TextView>(R.id.quick_query).apply {
            text = keyword
            visibility = if (keyword.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        hideFinished.setOnCheckedChangeListener { _, _ -> updateSelectedFilters() }
        panel.findViewById<View>(R.id.quick_reset).setOnClickListener {
            render(ListUrlBuilder())
            hideFinished.isChecked = false
        }
        panel.findViewById<View>(R.id.quick_apply).setOnClickListener {
            dismiss()
            onApply(selection())
        }
        panel.findViewById<View>(R.id.quick_advanced).setOnClickListener {
            dismiss()
            onAdvanced(selection())
        }
    }

    override fun onStop() {
        editing?.dismiss()
        editing = null
        super.onStop()
    }

    private fun savePreset() {
        val filters = selection()
        val input = EditTextDialogBuilder(context, null, context.getString(R.string.filter_preset_name))
        input.editText.filters = arrayOf(InputFilter.LengthFilter(32))
        val dialog = input.setTitle(R.string.save_filter_preset)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.page_menu_save, null).show()
        editing = dialog
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
            val name = input.text.trim()
            when {
                name.isEmpty() -> input.setError(context.getString(R.string.name_is_empty))
                !presets.save(name, filters) -> input.setError(context.getString(R.string.duplicate_name))
                else -> {
                    dialog.dismiss()
                    showPresets()
                }
            }
        }
    }

    private fun showPresets() {
        val group = panel.findViewById<ChipGroup>(R.id.filter_presets)
        group.removeAllViews()
        for ((name, filters) in presets.entries()) {
            group.addView(Chip(group.context).apply {
                text = name
                isCheckable = false
                setEnsureMinTouchTargetSize(true)
                setOnClickListener { render(filters) }
                setCloseIconResource(R.drawable.v_delete_x24)
                isCloseIconVisible = true
                closeIconContentDescription = context.getString(R.string.delete_filter_preset, name)
                setOnCloseIconClickListener {
                    editing = MaterialAlertDialogBuilder(context)
                        .setMessage(context.getString(R.string.delete_filter_preset, name))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.delete) { _, _ ->
                            presets.remove(name)
                            showPresets()
                        }.show()
                }
            })
        }
        panel.findViewById<View>(R.id.preset_strip).visibility = if (group.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun render(filters: ListUrlBuilder) {
        draft = filters
        val groups = listOf(categories, ratings, pages)
        groups.forEach {
            it.setOnCheckedStateChangeListener(null)
            it.removeAllViews()
        }
        val all = context.getString(R.string.download_all)
        val custom = context.getString(R.string.quick_custom)
        val category = if (filters.category == EhUtils.ALL_CATEGORY) EhUtils.NONE else filters.category
        choices(categories, category, listOf(
            EhUtils.NONE to all,
            EhUtils.MANGA to context.getString(R.string.quick_manga),
            EhUtils.DOUJINSHI to context.getString(R.string.quick_doujinshi),
        ), custom)
        choices(ratings, filters.minRating, listOf(-1 to all, 2 to "2★", 3 to "3★", 4 to "4★", 5 to "5★"), custom)
        val range = filters.pageFrom to filters.pageTo
        choices(pages, range, listOf((-1 to -1) to all, (-1 to 40) to "≤ 40", (41 to 100) to "41–100", (101 to -1) to "101+"),
            filters.pageRange() ?: all)
        groups.forEach { it.setOnCheckedStateChangeListener { _, _ -> updateSelectedFilters() } }
        updateSelectedFilters()
    }

    private fun updateSelectedFilters() {
        val filters = selection()
        save.isEnabled = filters.hasFilters
        selectedFilters.removeAllViews()
        if (hideFinished.isChecked) {
            addRemoval(hideFinished.text.toString()) { hideFinished.isChecked = false }
        }
        // Select the unrestricted choice in place so custom choices remain available.
        filters.categoryLabel(context)?.let { label ->
            addRemoval(label) { categories.check(categories.getChildAt(0).id) }
        }
        if (filters.minRating > 0) {
            addRemoval("≥${filters.minRating}★", context.getString(R.string.quick_remove_rating, filters.minRating)) {
                ratings.check(ratings.getChildAt(0).id)
            }
        }
        filters.pageRange()?.let { range ->
            addRemoval(context.getString(R.string.filter_page_range, range)) { pages.check(pages.getChildAt(0).id) }
        }
        if (filters.advanceSearch > 0) {
            fun addFlagRemoval(flag: Int, label: String) {
                addRemoval(label) {
                    draft = draft.copy(advanceSearch = draft.advanceSearch and flag.inv())
                    updateSelectedFilters()
                }
            }
            for ((flag, label) in advancedOptions) {
                if (filters.advanceSearch and flag != 0) addFlagRemoval(flag, context.getString(label))
            }
            for ((flag, label) in ignoredFilters) {
                if (filters.advanceSearch and flag != 0) {
                    addFlagRemoval(flag, context.getString(R.string.filter_ignore, context.getString(label)))
                }
            }
        }
        selectedFilters.isVisible = selectedFilters.childCount > 0
        panel.findViewById<TextView>(R.id.quick_advanced).setText(
            if (filters.advanceSearch > 0) R.string.filter_flags_active else R.string.quick_more,
        )
    }

    private fun addRemoval(
        label: String,
        description: String = context.getString(R.string.quick_remove_filter, label),
        remove: () -> Unit,
    ) {
        selectedFilters.addView(Chip(selectedFilters.context).apply {
            text = label
            ellipsize = TextUtils.TruncateAt.END
            contentDescription = description
            isCheckable = false
            isFocusable = true
            setEnsureMinTouchTargetSize(true)
            setChipBackgroundColorResource(R.color.quick_choice)
            setTextColor(context.getColorStateList(R.color.quick_choice_text))
            shapeAppearanceModel = shapeAppearanceModel.withCornerSize(resources.getDimension(R.dimen.surface_radius))
            // One accessible touch target for the entire chip, including the cross.
            setChipIconResource(R.drawable.v_close_dark_x24)
            setChipIconTintResource(R.color.action_ink)
            isChipIconVisible = true
            setOnClickListener { remove() }
        })
    }

    private fun <T> choices(group: ChipGroup, selected: T, values: List<Pair<T, String>>, custom: String) {
        val entries = if (values.any { it.first == selected }) values else values + (selected to custom)
        group.isSingleSelection = true
        group.isSelectionRequired = true
        for ((value, label) in entries) {
            val chip = Chip(group.context).apply {
                id = View.generateViewId()
                tag = value
                text = label
                chipStartPadding = 6 * resources.displayMetrics.density
                chipEndPadding = chipStartPadding
                preparePanelChoice()
            }
            group.addView(chip)
            if (value == selected) group.check(chip.id)
        }
    }

    internal fun selection(): ListUrlBuilder = source.copy().apply {
        category = categories.findViewById<Chip>(categories.checkedChipId).tag as Int
        if (draft.category == EhUtils.ALL_CATEGORY && category == EhUtils.NONE) category = EhUtils.ALL_CATEGORY
        minRating = ratings.findViewById<Chip>(ratings.checkedChipId).tag as Int
        val range = pages.findViewById<Chip>(pages.checkedChipId).tag as Pair<*, *>
        pageFrom = range.first as Int
        pageTo = range.second as Int
        val flags = draft.advanceSearch.coerceAtLeast(0)
        advanceSearch = if (flags != 0 || minRating > 0 || pageFrom > 0 || pageTo > 0) flags else -1
        setIndex(null)
        setJumpTo(null)
    }
}
