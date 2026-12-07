package app.pillion.core

import kotlin.test.Test
import kotlin.test.assertEquals

class TurnListTest {
    private fun ByteArray.hex() = joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

    @Test
    fun turnListRowMatchesGarminLayout() {
        val snapshot = NavigationSnapshot(
            active = true,
            turnIcon = NavigationSnapshot.TURN_ICON_RIGHT,
            nextTurnDistance = 1.2f,
            nextTurnUnit = "km",
            nextRoadName = "Vpravo na D55",
        )
        assertEquals(
            "0100230d029a99993f6b6d56707261766f206e6120443535",
            snapshot.packTurnListItem(1).hex(),
        )
    }

    @Test
    fun u16IsLittleEndian() {
        assertEquals("0301", NavigationSnapshot.u16(259).hex())
    }
}
