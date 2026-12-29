package com.hippo.ehviewer.widget

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.view.ViewCompat
import androidx.core.view.isVisible
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hippo.ehviewer.R
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.children
import android.view.ViewGroup

/** Browsing commands only. Selection actions live outside this transient overlay. */
class PageTools(context: Context, attrs: AttributeSet) : FrameLayout(context, attrs) {
    val primaryFab: FloatingActionButton by lazy { findViewById(R.id.tools_toggle) }
    private val card: ScrollView by lazy { findViewById(R.id.tools_card) }
    private val scrim: View by lazy { findViewById(R.id.tools_scrim) }
    var onExpand: (Boolean) -> Unit = {}
    var isExpanded = false
        private set

    override fun onFinishInflate() {
        super.onFinishInflate()
        ViewCompat.setAccessibilityPaneTitle(card, context.getString(R.string.browse_tools))
        scrim.setOnClickListener { close() }
    }

    fun bind(canOpen: () -> Boolean, execute: (Int) -> Unit) {
        renderToggle(false)
        primaryFab.setOnClickListener {
            if (isExpanded) close() else if (canOpen()) expand()
        }
        for (id in listOf(R.id.tool_drawer, R.id.tool_date, R.id.tool_last, R.id.tool_refresh)) {
            findViewById<View>(id).setOnClickListener {
                if (!isExpanded || !it.isShown) return@setOnClickListener
                // Unlock the drawer before dispatching a drawer action.
                close()
                if (canOpen()) execute(id)
            }
        }
        row(R.id.tool_refresh, R.string.refresh, R.drawable.v_refresh_dark_x24)
    }

    fun gallery(ranking: Boolean, popular: Boolean) {
        row(R.id.tool_drawer, if (ranking) R.string.toplist else R.string.quick_search,
            if (ranking) R.drawable.ic_baseline_format_list_numbered_24 else R.drawable.browse_saved)
        row(R.id.tool_date, if (ranking) R.string.tools_page else R.string.tools_date, R.drawable.v_go_to_dark_x24, !popular)
        row(R.id.tool_last, R.string.tools_gid, R.drawable.v_last_page_x24, !ranking && !popular)
    }

    fun favorites(local: Boolean) {
        row(R.id.tool_drawer, R.string.collections, R.drawable.v_heart_box_dark_x24)
        row(R.id.tool_date, R.string.tools_date, R.drawable.v_go_to_dark_x24, !local)
        row(R.id.tool_last, R.string.browse_last, R.drawable.v_last_page_x24, !local)
    }

    private fun row(id: Int, @StringRes label: Int, @DrawableRes icon: Int, visible: Boolean = true) {
        findViewById<TextView>(id).apply {
            isVisible = visible
            setText(label)
            val image = context.getDrawable(icon)!!.mutate().apply { setTint(context.getColor(R.color.action_ink)) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(image, null, null, null)
        }
    }

    private val obscured = mutableMapOf<View, Int>()

    private fun renderToggle(expanded: Boolean) {
        primaryFab.setImageResource(if (expanded) R.drawable.v_close_dark_x24 else R.drawable.browse_tools)
        primaryFab.contentDescription = context.getString(if (expanded) R.string.browse_close_tools else R.string.browse_tools)
        TooltipCompat.setTooltipText(primaryFab, primaryFab.contentDescription)
    }

    private fun expand() {
        isExpanded = true
        scrim.isVisible = true
        card.isVisible = true
        card.scrollTo(0, 0)
        // The 1dp search card must not intercept a tap intended to dismiss the scrim.
        translationZ = 4 * resources.displayMetrics.density
        for (view in (parent as ViewGroup).children) {
            if (view === this) continue
            obscured[view] = view.importantForAccessibility
            view.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        renderToggle(true)
        card.alpha = 0f
        card.animate().alpha(1f).setDuration(140).start()
        if (!isInTouchMode) findViewById<View>(R.id.tool_drawer).requestFocus()
        onExpand(true)
    }

    fun close() {
        if (!isExpanded) return
        isExpanded = false
        card.animate().cancel()
        card.isVisible = false
        scrim.isVisible = false
        translationZ = 0f
        obscured.forEach { (view, state) -> view.importantForAccessibility = state }
        obscured.clear()
        renderToggle(false)
        if (!isInTouchMode) primaryFab.requestFocus()
        onExpand(false)
    }
}
