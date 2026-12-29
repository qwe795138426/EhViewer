package com.hippo.ehviewer.gallery

/** The viewport and the decoded image can arrive in either order on the GL thread. */
internal class VisibleReading(private val total: Int, private val checkpoint: (() -> Unit)? = null) {
    private val shown = mutableSetOf<Int>()
    private var first = -1
    private var last = -1

    @Volatile
    var page = 0
        private set

    private var pending = false

    // onPause and onNewIntent may both refer to the same display event.
    @Synchronized
    fun takePage(): Int? {
        if (!pending) return null
        pending = false
        return page
    }

    fun viewport(start: Int, end: Int) {
        if (first == start && last == end) return
        first = start
        last = end
        record()
    }

    fun shown(index: Int) {
        shown.add(index)
        if (index in first..last) record()
    }

    fun unbind(index: Int) {
        shown.remove(index)
    }

    @Synchronized
    private fun record() {
        if (first !in 0 until total) return
        val end = last.coerceIn(first, total - 1)
        val viewed = (end downTo first).firstOrNull { it in shown } ?: return
        if (page == viewed + 1) return
        page = viewed + 1
        val notify = !pending
        pending = true
        if (notify) checkpoint?.invoke()
    }
}
