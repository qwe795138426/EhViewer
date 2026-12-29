package com.hippo.ehviewer.ui.scene

import android.view.View
import android.widget.TextView
import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.GalleryComment
import com.hippo.util.ReadableTime
import rikka.core.res.resolveColor

internal class CommentHeader(view: View) {
    val user: TextView = view.findViewById(R.id.user)
    private val time: TextView = view.findViewById(R.id.time)
    private val score: TextView = view.findViewById(R.id.comment_score)

    fun bind(value: GalleryComment) {
        val context = user.context
        val name = value.user?.takeUnless { it.isBlank() || it == "Anonymous" }
            ?: context.getString(R.string.comment_anonymous)
        user.text = if (value.uploader) context.getString(R.string.comment_user_uploader, name) else name
        time.text = if (value.time > 0) ReadableTime.getTimeAgo(value.time, user.resources) else null
        time.visibility = if (time.text.isNullOrEmpty()) View.GONE else View.VISIBLE
        val points = value.score
        if (value.id == 0L || points == 0) {
            score.visibility = View.GONE
            score.contentDescription = null
            score.text = null
        } else {
            val label = if (points > 0) "+$points" else points.toString()
            score.text = label
            score.contentDescription = context.getString(R.string.comment_score, label)
            score.setTextColor(context.theme.resolveColor(if (points > 0) androidx.appcompat.R.attr.colorPrimary else android.R.attr.textColorSecondary))
            score.visibility = View.VISIBLE
        }
    }
}
