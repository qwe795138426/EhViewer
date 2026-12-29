package com.hippo.ehviewer.ui.scene

import android.widget.TextView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.ListUrlBuilder

internal fun TextView.bindReadPosition(start: Int, pages: Int) {
    val index = if (pages > 0) start.coerceAtMost(pages - 1) else start
    contentDescription = null
    text = when {
        index <= 0 -> context.getString(R.string.read)
        pages <= 0 -> context.getString(R.string.read_from, index + 1)
        else -> {
            contentDescription = context.getString(R.string.resume_description, index + 1, pages)
            context.getString(R.string.resume_position, index + 1, pages)
        }
    }
}

internal fun tagQuery(tag: String, exclude: Boolean) = ListUrlBuilder().apply {
    val name = tag.substringAfter(':')
    val prefix = tag.dropLast(name.length)
    val exact = if (' ' in name) "$prefix\"$name$\"" else "$tag$"
    keyword = if (exclude) "-$exact" else exact
}
