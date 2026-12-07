package app.pillion.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TurnApproachTest {
    @Test
    fun countsDownThroughTheStretchMapsLeavesBlank() {
        val approach = TurnApproach()
        assertNull(approach.observe("right|Gilbert Rd", 70f, 25_000))
        assertNull(approach.observe("right|Gilbert Rd", 60f, 26_000)) // 10 m/s
        val countdown = approach.observe("right|Gilbert Rd", null, 28_000)!!
        assertEquals(countdown, approach.observe("right|Gilbert Rd", null, 29_000)) // stable while blank

        val snapshot = NavigationSnapshot(
            active = true,
            nextTurnDistance = countdown.meters,
            countdownFromMs = countdown.atMs,
            approachMetersPerSecond = countdown.metersPerSecond,
        )
        assertEquals(60f, snapshot.turnDistanceAt(26_000))
        assertEquals(30f, snapshot.turnDistanceAt(29_000))
        assertEquals(0f, snapshot.turnDistanceAt(40_000))
    }

    @Test
    fun noCountdownForANewTurnWithoutDistance() {
        val approach = TurnApproach()
        approach.observe("right|Gilbert Rd", 60f, 1_000)
        assertNull(approach.observe("continue|Ford St", null, 2_000))
    }
}
