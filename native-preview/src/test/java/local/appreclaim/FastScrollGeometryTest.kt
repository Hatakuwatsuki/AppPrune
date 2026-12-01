package local.appreclaim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FastScrollGeometryTest {
    @Test fun fastScrollRequiresAnExtraScreenOfContent() {
        assertNull(fastScrollThumbLengthDp(0, 700))
        assertNull(fastScrollThumbLengthDp(600, 700))
        assertNull(fastScrollThumbLengthDp(700, 700))
        assertNull(fastScrollThumbLengthDp(760, 700))
        assertNull(fastScrollThumbLengthDp(1399, 700))
        assertEquals(72, fastScrollThumbLengthDp(1400, 700))
    }

    @Test fun longerListsHaveShorterHandlesWithAVisibleMinimum() {
        val medium = checkNotNull(fastScrollThumbLengthDp(1792, 700))
        val longer = checkNotNull(fastScrollThumbLengthDp(4000, 700))
        val muchLonger = checkNotNull(fastScrollThumbLengthDp(40_000, 700))
        assertTrue(medium > longer && longer > muchLonger)
        assertEquals(52, fastScrollThumbLengthDp(1_000_000, 700))
    }

    @Test fun realEndpointsIncludeListsShorterThanOneExtraRow() {
        assertEquals(0f, ViewportPosition(0f, .07f, 160, 40).fraction, 0f)
        assertEquals(1f, ViewportPosition(.03f, 0f, 160, 40).fraction, 0f)
        assertEquals(0f, ViewportPosition(0f, 0f, 1, 1).fraction, 0f)
    }

    @Test fun subRowSeekUsesBothMeasuredBoundaryHeights() {
        val start = ViewportPosition(.02f, .08f, 200, 50)
        val delta = start.correction(.5f)
        val moved = ViewportPosition(start.before + delta / 200, start.after - delta / 50, 200, 50)
        assertEquals(2.4f, delta, .0001f)
        assertEquals(.5f, moved.fraction, .0001f)
        assertEquals(-delta, moved.correction(start.fraction), .0001f)
    }

    @Test fun aLongSeekCountsTheRowsOutsideTheViewport() {
        val start = ViewportPosition(3.5f, 996.5f, 80, 80)
        assertEquals(746.5f, start.errorInRows(.75f), .001f)
        assertEquals(0f, start.correction(start.fraction), .001f)
    }
}
