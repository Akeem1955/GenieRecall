package com.akimy.geniev2

import org.junit.Assert.*
import org.junit.Test

class GuideGeometryTest {
    @Test fun gridFitsDifferentWindowSizesAndRejectsCellsOutsideTheImage() {
        val portrait = GuideRect(20, 40, 404, 808)
        val grid = GuideGrid(portrait, 1f)
        assertEquals(8, grid.columns)
        assertEquals(16, grid.rows)
        assertEquals(GuideRect(20, 40, 92, 112), grid.region("a1"))
        assertEquals(GuideRect(332, 736, 404, 808), grid.region("H16"))
        for (invalid in listOf("I1", "A17", "A0", "07", "AA1")) assertNull(grid.region(invalid))
        val landscape = GuideGrid(GuideRect(0, 0, 1440, 896), 2f)
        assertEquals(15, landscape.columns)
        assertEquals(10, landscape.rows)
    }

    @Test fun aRegionBoxMapsPreciselyIntoTheActiveWindow() {
        val region = GuideRect(60, 100, 260, 300)
        assertEquals(GuideRect(80, 140, 160, 260), region.normalizedBox(100, 200, 500, 800))
        assertNull(region.normalizedBox(0, 0, 1001, 1000))
        assertNull(region.normalizedBox(500, 0, 400, 999))
    }
}
