package app.pillion.core

import kotlinx.coroutines.flow.MutableStateFlow

data class NavigationSnapshot(
    val active: Boolean = false,
    val turnIcon: Byte = TURN_ICON_CONTINUE,
    val nextTurnDistance: Float = 0f,
    val nextTurnUnit: String = "m",
    val nextRoadName: String = "",
    val remainingDistance: Float = 0f,
    val remainingUnit: String = "km",
    val remainingTimeMinutes: Int = 0,
    val etaMinutesAfterMidnight: Int = -1,
    val bannerText: String = "",
) {
    /**
     * Packs Service 19 (NAVIGATION_INFO_UPDATE) matching libnaviliteprotocol.so
     * GetNavigationInfoUpdateMessage:
     *   [0]      turnIcon (UInt8)
     *   [1..4]   nextTurnDistance (Float32 LE)
     *   [5]      nextTurnUnit.size (UInt8)
     *   [6]      nextRoadName.size (UInt8)
     *   [7..10]  remainingDistance (Float32 LE)
     *   [11]     remainingUnit.size (UInt8)
     *   [12..15] remainingTimeMinutes (Int32 LE)
     *   [16]     laneInfo.size (UInt8, 0)
     *   [17..]   nextTurnUnit UTF-8 + nextRoadName UTF-8 + remainingUnit UTF-8
     */
    fun packNavigationInfo(): ByteArray {
        val unit1 = nextTurnUnit.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val road = nextRoadName.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val unit2 = remainingUnit.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val out = ByteArray(17 + unit1.size + road.size + unit2.size)
        out[0] = turnIcon
        writeInt32Le(out, 1, nextTurnDistance.toRawBits())
        out[5] = unit1.size.toByte()
        out[6] = road.size.toByte()
        writeInt32Le(out, 7, remainingDistance.toRawBits())
        out[11] = unit2.size.toByte()
        writeInt32Le(out, 12, remainingTimeMinutes)
        out[16] = 0 // laneInfo count
        var offset = 17
        unit1.copyInto(out, offset); offset += unit1.size
        road.copyInto(out, offset); offset += road.size
        unit2.copyInto(out, offset)
        return out
    }

    /** Packs Service 1 (ETA_UPDATE): UInt32 LE of minutesAfterMidnight (hour * 60 + minute). */
    fun packEta(): ByteArray? {
        if (etaMinutesAfterMidnight !in 0 until 24 * 60) return null
        val out = ByteArray(4)
        writeInt32Le(out, 0, etaMinutesAfterMidnight)
        return out
    }

    companion object {
        private const val MAX_STRING_BYTES = 144

        // Garmin StreetCross NavInfo.TurnArrowIconType ordinals
        const val TURN_ICON_ARRIVING: Byte = 0
        const val TURN_ICON_KEEP_LEFT: Byte = 6
        const val TURN_ICON_KEEP_RIGHT: Byte = 7
        const val TURN_ICON_CONTINUE: Byte = 8
        const val TURN_ICON_EXIT_LEFT: Byte = 10
        const val TURN_ICON_EXIT_RIGHT: Byte = 11
        const val TURN_ICON_ROUNDABOUT: Byte = 14
        const val TURN_ICON_SHARP_LEFT: Byte = 32
        const val TURN_ICON_SHARP_RIGHT: Byte = 33
        const val TURN_ICON_LEFT: Byte = 34
        const val TURN_ICON_RIGHT: Byte = 35
        const val TURN_ICON_UTURN_LEFT: Byte = 36
        const val TURN_ICON_UTURN_RIGHT: Byte = 37

        private fun writeInt32Le(buf: ByteArray, offset: Int, value: Int) {
            buf[offset] = (value and 0xff).toByte()
            buf[offset + 1] = ((value ushr 8) and 0xff).toByte()
            buf[offset + 2] = ((value ushr 16) and 0xff).toByte()
            buf[offset + 3] = ((value ushr 24) and 0xff).toByte()
        }
    }
}

object NavigationState {
    val snapshot = MutableStateFlow(NavigationSnapshot())
    val active = MutableStateFlow(false)
    val turnText = MutableStateFlow("")
    val eta = MutableStateFlow("")
    val distance = MutableStateFlow("")
    val turnIcon = MutableStateFlow<Byte>(NavigationSnapshot.TURN_ICON_CONTINUE)

    fun update(next: NavigationSnapshot) {
        snapshot.value = next
        active.value = next.active
        turnText.value = next.nextRoadName
        turnIcon.value = next.turnIcon
    }

    fun clear() {
        update(NavigationSnapshot(active = false))
    }
}
