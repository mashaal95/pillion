package app.pillion.protocol

/** NaviLite frameType for messages the phone sends to the bike (observed on the wire). */
internal const val FRAME_TYPE_PHONE: Int = 6

/** NaviLite payloadDataType values. */
internal const val PDT_VALUE: Int = 0
internal const val PDT_POINTER: Int = 1

/** NaviLite service-type identifiers (the message catalogue we use). */
internal object ServiceType {
    // handshake
    const val ESN_UPDATE = 66
    const val ESN_ACK = 81
    const val AUTH_REQUEST = 33
    const val AUTH_ACK = 82
    const val SEC_DATA = 83
    const val SEC_DATA_ACK = 84
    // image channel
    const val IMAGE = 0
    const val IMAGE_ACK = 80
    /** Phone -> dash, empty payload: the reply to the dash asking for the map to stop. */
    const val IMAGE_STOPPED = 20
    // post-auth setup burst
    const val NAV_STATUS = 2
    const val DAY_NIGHT = 31
    const val HOME = 10
    const val OFFICE = 11
    const val GPS = 13
    const val APP_SETTING = 12
    const val ZOOM = 14
    const val ROAD = 3
    const val SPEED_LIMIT = 17
    const val VIA_POINT_COUNT = 18
    const val NAVIGATION_INFO = 19
    const val ETA = 1
    const val CUR_ROAD_NAME = 3
    // route guidance (what StreetCross sends so the dash fills its left turn panel)
    const val ROUTE_CALC_PROGRESS = 15
    const val TBT_LIST = 5
    const val TBT_LIST_DATA = 97
    const val ACTIVE_TBT_INDEX = 6
    // dash -> phone: payload[0] is a content type (1 = map, 2 = turn list)
    const val START_CONTENT_REQUEST = 55
    const val STOP_CONTENT_REQUEST = 56
}
