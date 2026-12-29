package com.hippo.ehviewer.spider

/** Called under the fetcher lock. Only advance the book cursor when a slot is free. */
internal class DownloadWindow(private val size: Int, private val slots: Int) {
    private var cursor = 0

    fun revisit(index: Int) {
        cursor = minOf(index, cursor)
    }

    fun next(
        active: Set<Int>,
        visible: Collection<Int>,
        nearby: List<Int>,
        done: (Int) -> Boolean,
    ): Int? {
        if (active.size >= slots) return null
        fun needed(index: Int) = index in 0 until size && index !in active && !done(index)
        visible.firstOrNull(::needed)?.let { return it }
        nearby.firstOrNull(::needed)?.let { return it }
        while (cursor < size) {
            val index = cursor++
            if (needed(index)) return index
        }
        return null
    }
}
