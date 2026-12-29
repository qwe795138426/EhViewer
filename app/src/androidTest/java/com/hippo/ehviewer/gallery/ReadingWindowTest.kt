package com.hippo.ehviewer.gallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReadingWindowTest {
    private val window = ReadingWindow()

    @Test fun readingDirectionSurvivesRebinding() {
        window.move(49, 49)
        assertEquals(listOf(50, 51, 48, 52, 53), window.neighbors(100, 5))
        window.move(48, 48)
        assertFalse(window.move(48, 48))
        assertEquals(listOf(47, 46, 49, 45, 44), window.neighbors(100, 5))
        assertEquals(listOf(47), window.neighbors(100, 1))
    }

    @Test fun spreadsAndScrollExcludeEveryVisiblePage() {
        window.move(10, 11)
        assertEquals(listOf(12, 13, 9), window.neighbors(40, 3))
        window.move(20, 24)
        assertEquals(listOf(25, 26, 19), window.neighbors(40, 3))
        window.move(10, 13)
        assertEquals(listOf(9, 8, 14), window.neighbors(40, 3))
    }

    @Test fun boundariesAndDisabledPreloading() {
        window.move(0, 0)
        assertEquals(emptyList<Int>(), window.neighbors(1, 5))
        assertEquals(emptyList<Int>(), window.neighbors(5, 0))
        assertEquals(listOf(1, 2, 3), window.neighbors(4, 100))
        window.move(3, 3)
        assertEquals(listOf(2, 1, 0), window.neighbors(4, 100))
    }
}
