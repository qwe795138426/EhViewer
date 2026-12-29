package com.hippo.glgallery

import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressGlyphTest {
    @Test fun progressTextUsesAvailableGlyphs() {
        val glyphs = GalleryView.PAGE_GLYPHS.toCharArray()
        for (ch in "1234567890 \u00b7 100%") {
            assertTrue("Missing glyph: $ch", glyphs.binarySearch(ch) >= 0)
        }
    }
}
