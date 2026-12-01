package local.appreclaim

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UiMotionTest {
    @Test fun drawerKeepsItsOpeningAndDeceleratesFromTheStartOnReturn() {
        val open = drawerSpec(1f, open = true)
        assertEquals(290, open.durationMillis)
        assertEquals(0f, open.easing.transform(0f), .0001f)
        assertEquals(1f, open.easing.transform(1f), .0001f)
        assertTrue((0..100).map { open.easing.transform(it / 100f) }.zipWithNext().all { (a, b) -> b > a })

        val close = drawerSpec(1f, open = false)
        assertEquals(185, close.durationMillis)
        assertTrue(close.easing.transform(.1f) > .15f)
        val steps = (0..10).map { close.easing.transform(it / 10f) }.zipWithNext { a, b -> b - a }
        assertTrue(steps.zipWithNext().all { (a, b) -> a > b && b > 0f })
        assertEquals(93, drawerSpec(.5f, open = false).durationMillis)
        assertEquals(0, drawerSpec(0f, open = true).durationMillis)
    }

    @Test fun removalCompletesTheLineBeforeFolding() {
        val timing = RemovalTiming
        val mark = timing.strikeMs.toFloat()
        val total = timing.totalMs.toFloat()
        assertEquals(0f, timing.strike(0f), .0001f)
        assertEquals(.5f, timing.strike(mark / 2f), .0001f)
        assertEquals(1f, timing.strike(mark), .0001f)
        assertEquals(0f, timing.shadeAlpha(0f), .0001f)
        assertEquals(.13f, timing.shadeAlpha(mark / 2f), .0001f)
        assertEquals(.26f, timing.shadeAlpha(mark), .0001f)
        assertEquals(.26f, timing.shadeAlpha(total), .0001f)
        assertEquals(0f, timing.fold(mark), .0001f)
        assertTrue(timing.fold((mark + total) / 2f) in 0.01f..0.99f)
        assertEquals(1f, timing.fold(total), .0001f)
        assertTrue(timing.totalMs < 400)
    }
}
