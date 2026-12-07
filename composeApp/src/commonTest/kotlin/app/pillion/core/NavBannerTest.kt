package app.pillion.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class NavBannerTest {
    @Test
    fun combinesTurnAndDestination() {
        assertEquals(
            "30 m Turn left onto High St / 10 min 9:45pm",
            NavBanner.format("30 m", "Turn left onto High St", 10, 21 * 60 + 45),
        )
    }

    @Test
    fun longRoadNameKeepsDistanceAndDestination() {
        val banner = NavBanner.format("1.2 km", "Turn right onto Very Long Boulevard Name Towards The City Centre", 512, 7 * 60 + 5)
        assertTrue(banner.startsWith("1.2 km Turn right"), banner)
        assertTrue(banner.endsWith("… / 8 h 32 min 7:05am"), banner)
        assertTrue(banner.length <= NavBanner.MAX_CHARS, banner)
    }

    @Test
    fun omitsMissingParts() {
        assertEquals("Head north", NavBanner.format("", "Head north", 0, -1))
        assertEquals("200 m / 12:00pm", NavBanner.format("200 m", "", 0, 12 * 60))
    }
}
