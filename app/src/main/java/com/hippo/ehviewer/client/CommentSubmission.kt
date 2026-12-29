package com.hippo.ehviewer.client

import com.hippo.ehviewer.R
import com.hippo.ehviewer.client.data.GalleryCommentList
import com.hippo.ehviewer.client.exception.EhException
import com.hippo.util.loadHtml
import com.hippo.util.toBBCode
import okhttp3.FormBody
import okhttp3.RequestBody
import okio.BufferedSink

// Keep the site's explicit refusal available to the UI without recording its text in logs.
internal class CommentRejected(val reason: String) : EhException(R.string.comment_failed)

/** Freeze the evidence at the tap, before the list can refresh or be rebound. */
internal class CommentSubmission(val text: String, val editId: Long?, before: GalleryCommentList?) {
    private val known = before?.comments.orEmpty().mapTo(hashSetOf()) { it.id }
    private val original = before?.comments?.singleOrNull { it.id == editId && it.editable }?.let { it.user to it.comment }

    fun form(): RequestBody {
        val form = FormBody.Builder().apply {
            if (editId == null) {
                add("commenttext_new", text)
            } else {
                add("commenttext_edit", text)
                add("edit_comment", editId.toString())
            }
        }.build()
        // A lost response doesn't mean the server didn't receive the comment.
        return object : RequestBody() {
            override fun isOneShot() = true
            override fun contentType() = form.contentType()
            override fun contentLength() = form.contentLength()
            override fun writeTo(sink: BufferedSink) = form.writeTo(sink)
        }
    }

    fun confirmedBy(after: GalleryCommentList): Boolean {
        val rows = after.comments ?: return false
        val expected = text.normalize()
        if (expected.isBlank()) return false
        // Round-trip the same HTML and formatting as the editor, without fetching inline images.
        fun matches(html: String?) = html != null && loadHtml(html).toBBCode().normalize() == expected
        if (editId != null) {
            val (author, previous) = original ?: return false
            if (previous == null || matches(previous)) return false
            val target = rows.singleOrNull { it.id == editId } ?: return false
            return target.editable && target.user == author && matches(target.comment)
        }
        val added = rows.singleOrNull {
            it.id > 0 && it.id !in known && it.editable && matches(it.comment)
        } ?: return false
        return rows.count { it.id == added.id } == 1
    }

    private fun String.normalize() = replace("\r\n", "\n").trim()
}
