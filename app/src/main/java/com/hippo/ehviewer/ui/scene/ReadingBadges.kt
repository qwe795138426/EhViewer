package com.hippo.ehviewer.ui.scene

import android.view.View
import android.widget.TextView
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.hippo.ehviewer.EhApplication
import com.hippo.ehviewer.R
import com.hippo.ehviewer.Settings
import com.hippo.ehviewer.dao.ReadingMark
import com.hippo.ehviewer.widget.TileThumb
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private val ReadingMark.finished: Boolean get() = total > 0 && page >= total

private val GalleryHolder.detailsVisible: Boolean get() = thumb !is TileThumb || Settings.thumbShowTitle

internal fun TextView.bindReadingMark(mark: ReadingMark?) {
    if (mark == null || !Settings.showReadingMarks) {
        visibility = View.GONE
        text = null
        return
    }
    val (label, color) = when {
        mark.page <= 0 -> context.getString(R.string.reading_visited) to 0xFF41464C
        mark.finished -> context.getString(R.string.reading_finished) to 0xFF00695C
        else -> context.getString(R.string.reading_at_page, mark.page) to 0xFF325A91
    }
    background?.mutate()?.setTint(color.toInt()) ?: setBackgroundColor(color.toInt())
    text = label
    visibility = View.VISIBLE
}

internal fun GalleryHolder.bindReadingMark(row: ReadingMark?) {
    val visible = row?.takeIf { detailsVisible && Settings.showReadingMarks && it.gid == markGid }
    mark.bindReadingMark(visible)
    if (visible != null && visible.page > 0 && visible.page < visible.total) {
        readingProgress.max = visible.total
        readingProgress.progress = visible.page
        readingProgress.visibility = View.VISIBLE
    } else {
        readingProgress.visibility = View.GONE
        readingProgress.progress = 0
    }
    thumb.alpha = if (visible?.finished == true && Settings.dimFinishedCovers) 0.45f else 1f
}

/** One Room observation for the visible cards, never a query per bind. */
internal class ReadingBadges(private val list: RecyclerView) : DefaultLifecycleObserver {
    private var active: LifecycleOwner? = null
    private var observed = emptySet<Long>()
    private var job: Job? = null
    private var pending = false
    private val cards = mutableSetOf<GalleryHolder>()
    private var marks = emptyMap<Long, ReadingMark>()
    private var appearance = preferences()

    private fun preferences() = Triple(Settings.showReadingMarks, Settings.dimFinishedCovers, Settings.thumbShowTitle)

    override fun onStart(owner: LifecycleOwner) {
        active = owner
        schedule()
    }

    override fun onStop(owner: LifecycleOwner) {
        active = null
        job?.cancel()
        job = null
        observed = emptySet()
    }

    fun bind(holder: GalleryHolder, attached: Boolean) {
        holder.bindReadingMark(if (attached) marks[holder.markGid] else null)
        if (attached) cards.add(holder) else if (!cards.remove(holder)) return
        schedule()
    }

    fun refresh() {
        val current = preferences()
        if (appearance == current) return
        appearance = current
        cards.forEach { it.bindReadingMark(marks[it.markGid]) }
        schedule()
    }

    private fun schedule() {
        if (pending || active == null) return
        pending = true
        // Sample membership during a fling instead of cancelling and rebuilding the
        // Room query every frame. Bound marks and privacy changes still paint synchronously.
        val delay = if (list.scrollState == RecyclerView.SCROLL_STATE_IDLE) 0L else 80L
        list.postOnAnimationDelayed({
            pending = false
            val owner = active ?: return@postOnAnimationDelayed
            val ids = if (Settings.showReadingMarks) {
                cards.mapNotNullTo(linkedSetOf()) { if (it.detailsVisible) it.markGid else null }
            } else emptySet()
            if (ids == observed && (ids.isNotEmpty() || marks.isEmpty())) return@postOnAnimationDelayed
            job?.cancel()
            observed = ids
            if (ids.isEmpty()) {
                update(emptyMap())
                return@postOnAnimationDelayed
            }
            job = owner.lifecycleScope.launch {
                EhApplication.ehDatabase.historyDao().marks(ids.toList()).collect { rows ->
                    update(rows.associateBy { it.gid })
                }
            }
        }, delay)
    }

    private fun update(next: Map<Long, ReadingMark>) {
        val previous = marks
        marks = next
        for (holder in cards) {
            val gid = holder.markGid ?: continue
            if (previous[gid] != next[gid]) holder.bindReadingMark(next[gid])
        }
    }
}
