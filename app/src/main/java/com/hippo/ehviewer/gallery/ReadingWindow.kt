package com.hippo.ehviewer.gallery

/** Runs on the reader's GL thread. Direction follows page numbers, not the order views bind. */
internal class ReadingWindow {
    var first = -1
        private set
    var last = -1
        private set
    private var forward = true

    fun move(start: Int, end: Int): Boolean {
        if (first == start && last == end) return false
        if (start != first) forward = start > first
        first = start
        last = end
        return true
    }

    fun neighbors(size: Int, count: Int): List<Int> {
        if (count <= 0 || first !in 0 until size || last !in first until size) return emptyList()
        var before = first - 1
        var after = last + 1
        // Give the reading direction two places, then reserve one for flipping back.
        return buildList {
            while (this.size < count && (before >= 0 || after < size)) {
                val preferAfter = if (this.size % 3 == 2) !forward else forward
                if (after < size && (preferAfter || before < 0)) add(after++) else add(before--)
            }
        }
    }
}
