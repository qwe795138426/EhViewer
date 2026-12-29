package com.hippo.ehviewer.widget

import android.content.Context
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.AttributeSet
import androidx.annotation.ArrayRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.text.buildSpannedString
import androidx.core.text.inSpans
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.hippo.ehviewer.R

/** The selection belongs to the open panel. Only the parent dialog commits settings. */
class ReaderOption(context: Context, attrs: AttributeSet) : AppCompatTextView(context, attrs) {
    private val label = text.toString()
    private var picker: AlertDialog? = null
    private var restoreSelection: ((Int) -> Unit)? = null
    var selection = 0
        private set

    override fun getAccessibilityClassName(): CharSequence = android.widget.Button::class.java.name

    fun bind(@ArrayRes array: Int, initial: Int, changed: () -> Unit = {}) {
        val entries = resources.getStringArray(array)
        fun select(index: Int) {
            selection = index.coerceIn(entries.indices)
            text = buildSpannedString {
                append(label)
                append('\n')
                inSpans(ForegroundColorSpan(context.getColor(R.color.action_ink)), RelativeSizeSpan(0.92f)) {
                    append(entries[selection])
                }
            }
        }
        select(initial)
        restoreSelection = { index ->
            select(index)
            changed()
        }
        setOnClickListener {
            if (picker != null) return@setOnClickListener
            picker = MaterialAlertDialogBuilder(context)
                .setTitle(label)
                .setSingleChoiceItems(entries, selection) { dialog, which ->
                    select(which)
                    changed()
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener { picker = null }
                .show()
        }
    }

    override fun onSaveInstanceState(): android.os.Parcelable = android.os.Bundle().apply {
        putParcelable("parent", super@ReaderOption.onSaveInstanceState())
        putInt("selection", selection)
    }

    override fun onRestoreInstanceState(state: android.os.Parcelable?) {
        if (state !is android.os.Bundle) return super.onRestoreInstanceState(state)
        @Suppress("DEPRECATION")
        super.onRestoreInstanceState(state.getParcelable("parent"))
        restoreSelection?.invoke(state.getInt("selection"))
    }

    override fun onDetachedFromWindow() {
        picker?.dismiss()
        picker = null
        super.onDetachedFromWindow()
    }
}
