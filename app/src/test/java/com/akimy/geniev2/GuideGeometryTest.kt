package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test

class GuideGeometryTest {
    @Test fun screenshotBoxesClipToTheActiveWindow() {
        val window = GuideRect(20, 40, 404, 808)
        assertEquals(GuideRect(20, 40, 120, 55), GuideRect(0, 20, 120, 55).intersect(window))
        assertNull(GuideRect(0, 0, 40, 40).intersect(window))
    }
}
