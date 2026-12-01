package local.appreclaim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SectionFoldTest {
    @Test fun cardsAndTheirSpacingContractIntoTheSameLayoutHeight() {
        val full = 80
        val heights = (10 downTo 0).map { foldRowHeight(full, it / 10f) }
        assertEquals(full, heights.first())
        assertEquals(0, heights.last())
        assertTrue(heights.zipWithNext().all { (a, b) -> a > b })
        assertEquals(40, foldRowHeight(full, .5f))
    }

    @Test fun openingPreviewCoversTheViewportWithABoundedRowCount() {
        val row = 192
        val viewport = 1948
        val maxRows = foldPreviewLimit(viewport, row)
        assertEquals(12, maxRows)
        assertTrue(maxRows * row >= viewport)
        assertEquals(4, foldPreviewLimit(0, row))
    }

    @Test fun reversingAGroupStartsFromItsCurrentHeight() {
        assertEquals(200, foldDuration(1f, 0f))
        assertEquals(235, foldDuration(0f, 1f))
        assertEquals(100, foldDuration(.5f, 0f))
        assertEquals(118, foldDuration(.5f, 1f))
        assertEquals(0, foldDuration(1f, 1f))
    }
}
