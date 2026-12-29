package com.hippo.ehviewer.ui.fragment

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.SwitchPreferenceCompat
import androidx.preference.forEach
import androidx.recyclerview.widget.RecyclerView
import com.hippo.ehviewer.R
import rikka.core.res.resolveColor

/** Keep AndroidX preference binding, keyboard navigation, dependency handling and saved keys. */
internal fun PreferenceGroup.prepareWidgets(destinations: Boolean) {
    forEach { row ->
        when {
            row is PreferenceGroup -> {
                row.isIconSpaceReserved = false
                row.prepareWidgets(destinations)
            }
            row is SwitchPreferenceCompat -> row.widgetLayoutResource = R.layout.settings_switch
            destinations -> row.widgetLayoutResource = R.layout.settings_chevron
        }
    }
}

/** One continuous surface per visible category, including after a dependent row is hidden. */
internal class SettingsSections(private val list: RecyclerView) : RecyclerView.ItemDecoration(),
    RecyclerView.OnChildAttachStateChangeListener {
    private val density = list.resources.displayMetrics.density
    private val radius = 12 * density
    private val surface = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = list.context.theme.resolveColor(R.attr.contentColorPrimary)
    }
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)

    init {
        list.addItemDecoration(this)
        list.addOnChildAttachStateChangeListener(this)
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val adapter = parent.adapter as? PreferenceGroupAdapter ?: return
        val start = parent.paddingLeft.toFloat()
        val end = (parent.width - parent.paddingRight).toFloat()
        for (i in 0 until parent.childCount) {
            val row = parent.getChildAt(i)
            val position = parent.getChildAdapterPosition(row)
            if (position == RecyclerView.NO_POSITION || adapter.getItem(position) is PreferenceCategory) continue
            val top = row.y
            val bottom = top + row.height
            c.drawRoundRect(start, top, end, bottom, radius, radius, surface)
            if (position > 0 && adapter.getItem(position - 1) !is PreferenceCategory) {
                c.drawRect(start, top, end, top + radius, surface)
            }
            if (position + 1 < adapter.itemCount && adapter.getItem(position + 1) !is PreferenceCategory) {
                c.drawRect(start, bottom - radius, end, bottom, surface)
            }
        }
    }

    override fun onChildViewAttachedToWindow(view: View) {
        val adapter = list.adapter as? PreferenceGroupAdapter ?: return
        val position = list.getChildAdapterPosition(view)
        if (position == RecyclerView.NO_POSITION) return
        val heading = adapter.getItem(position) is PreferenceCategory
        val title = view.findViewById<TextView>(android.R.id.title) ?: return
        if (heading) {
            title.setTextColor(view.context.getColor(R.color.action_ink))
            title.typeface = medium
            title.textSize = 14f
        } else {
            view.minimumHeight = maxOf(view.minimumHeight, (52 * density).toInt())
            title.setSingleLine(false)
            title.textSize = 15f
            view.findViewById<TextView>(android.R.id.summary)?.textSize = 13f
            view.findViewById<ImageView>(android.R.id.icon)?.apply {
                if (drawable != null) {
                    setColorFilter(context.getColor(R.color.action_ink))
                    title.typeface = medium
                }
            }
        }
    }

    override fun onChildViewDetachedFromWindow(view: View) = Unit
}
