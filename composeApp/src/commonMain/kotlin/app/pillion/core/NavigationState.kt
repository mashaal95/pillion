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
    /**
     * Google Maps drops the distance for the last ~50 m of a turn. When set, [nextTurnDistance]
     * (metres) is the last one Maps gave, observed at this time, and the dash counts down from it.
     */
    val countdownFromMs: Long = 0L,
    val approachMetersPerSecond: Float = 0f,
) {
    /** Turn distance to show at [nowMs], counting down through the stretch Maps leaves blank. */
    fun turnDistanceAt(nowMs: Long): Float {
        if (countdownFromMs <= 0L || approachMetersPerSecond <= 0f) return nextTurnDistance
        val travelled = approachMetersPerSecond * (nowMs - countdownFromMs).coerceAtLeast(0L) / 1000f
        val left = (nextTurnDistance - travelled).coerceAtLeast(0f)
        return (left / 10f).toInt() * 10f // Maps' own 10 m steps
    }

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
    fun packNavigationInfo(nowMs: Long = countdownFromMs): ByteArray {
        val turnDistance = turnDistanceAt(nowMs)
        val unit1 = nextTurnUnit.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val road = nextRoadName.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val unit2 = remainingUnit.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val out = ByteArray(17 + unit1.size + road.size + unit2.size)
        out[0] = turnIcon
        writeInt32Le(out, 1, turnDistance.toRawBits())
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

    /**
     * Packs Service 97 (TBT_LIST_DATA), one turn-list row:
     *   u16 index, u8 icon, u8 text.size, u8 unit.size, f32 distance, unit UTF-8, text UTF-8
     */
    fun packTurnListItem(index: Int): ByteArray {
        val unit = nextTurnUnit.encodeToByteArray().take(16).toByteArray()
        val text = nextRoadName.encodeToByteArray().take(MAX_STRING_BYTES).toByteArray()
        val out = ByteArray(9 + unit.size + text.size)
        out[0] = (index and 0xff).toByte()
        out[1] = ((index ushr 8) and 0xff).toByte()
        out[2] = turnIcon
        out[3] = text.size.toByte()
        out[4] = unit.size.toByte()
        writeInt32Le(out, 5, nextTurnDistance.toRawBits())
        unit.copyInto(out, 9)
        text.copyInto(out, 9 + unit.size)
        return out
    }

    /** Identifies the manoeuvre; a change means the rider has moved on to the next turn. */
    val manoeuvreKey: String get() = "$turnIcon|$nextRoadName"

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

        /** u16 little-endian, as used by TBT_LIST count, ACTIVE_TBT_INDEX and VIA_POINT_COUNT. */
        fun u16(value: Int): ByteArray = byteArrayOf((value and 0xff).toByte(), ((value ushr 8) and 0xff).toByte())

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
