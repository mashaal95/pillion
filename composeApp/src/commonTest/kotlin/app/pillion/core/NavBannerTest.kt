package app.pillion.core

import kotlin.test.Test
import kotlin.test.assertEquals

class NavBannerTest {
    @Test
    fun bottomBarSummarisesTheTrip() {
        assertEquals("807 km · 8 h 32 min · ETA 8:09am", NavBanner.format("807 km", 512, 8 * 60 + 9))
    }

    @Test
    fun omitsMissingParts() {
        assertEquals("", NavBanner.format("", 0, -1))
        assertEquals("5.4 km · ETA 12:00pm", NavBanner.format("5.4 km", 0, 12 * 60))
    }

    @Test
    fun leftPanelGetsJustTheStreet() {
        assertEquals("Gilbert Rd", NavBanner.street("Turn right onto Gilbert Rd"))
        assertEquals("Cramer St", NavBanner.street("Head north on Cramer St"))
        assertEquals("City Centre", NavBanner.street("towards City Centre"))
        assertEquals("Turn left", NavBanner.street("Turn left"))
    }
}
