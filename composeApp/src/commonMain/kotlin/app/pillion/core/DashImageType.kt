package app.pillion.core

/**
 * The `imageType` byte that prefixes every IMAGE_FRAME_UPDATE payload. StreetCross picks it per frame
 * from its map engine (JCV when a junction view is showing, otherwise EXPANDED or NAVIGATION); the dash
 * evidently has a distinct layout for each. Values match `NaviLiteImageType` in StreetCross 1.87.
 */
enum class DashImageType(val wire: Int, val label: String, val detail: String) {
    Expanded(3, "Expanded navigation (3)", "Pillion's original behaviour."),
    Navigation(0, "Navigation (0)", "StreetCross's normal map view."),
    JunctionView(1, "Junction view (1)", "StreetCross's junction view image."),
    Other(4, "Other (4)", "Generic image.");

    companion object {
        val DEFAULT = Expanded
        fun fromName(name: String?): DashImageType = values().firstOrNull { it.name == name } ?: DEFAULT
        fun fromWire(wire: Int): DashImageType = values().firstOrNull { it.wire == wire } ?: DEFAULT
    }
}
