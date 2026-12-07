package app.pillion.android

import android.util.Log
import app.pillion.core.ScreenSource

/**
 * v40's STATUS -> PROMOTE -> DASH -> DEMOTE behaviour, without replacing test-base's
 * loopback helper, CCU size negotiation, or RFCOMM/ACK loop.
 */
class DashModeScreenSource(
    private val dash: DashStreamScreenSource,
) : ScreenSource {
    private enum class Mode { STATUS, PROMOTING, DASH }
    private val status = StatusScreenSource()
    @Volatile private var mode = Mode.STATUS
    @Volatile private var promoteStartFrameSeq = 0L
    @Volatile private var promotedAtMs = 0L
    @Volatile private var reportedStall = false

    override fun start() {
        status.start()
        dash.start()
    }

    override fun resizeOutput(width: Int, height: Int) {
        status.resizeOutput(width, height)
        dash.resizeOutput(width, height)
    }

    override fun latestFrame(): ByteArray? = when (mode) {
        Mode.STATUS -> status.latestFrame()
        Mode.PROMOTING -> {
            val fresh = dash.receivedFrameSequence() > promoteStartFrameSeq
            val frame = if (fresh) dash.latestFrame() else null
            if (frame == null && !reportedStall && System.currentTimeMillis() - promotedAtMs > STALL_MS) {
                // Seen as: phone blinks, dash shows the turn panel but no map.
                reportedStall = true
                Log.w(TAG, "VD: no frame from the helper ${STALL_MS}ms after PROMOTE (fresh=$fresh)")
            }
            if (frame == null) status.latestFrame()
            else {
                mode = Mode.DASH
                Log.i(TAG, "VD first fresh frame; STATUS -> DASH")
                frame
            }
        }
        Mode.DASH -> dash.latestFrame() ?: status.latestFrame()
    }

    fun promote(component: String) {
        // Arm the cover *before* sending PROMOTE. Do not reveal the old task's
        // JPEG during relocation or a delayed VD restart.
        promoteStartFrameSeq = dash.receivedFrameSequence()
        promotedAtMs = System.currentTimeMillis()
        reportedStall = false
        status.reset()
        mode = Mode.PROMOTING
        dash.promote(component)
        Log.i(TAG, "STATUS -> PROMOTING $component")
    }

    fun demote() {
        mode = Mode.STATUS
        status.reset()
        dash.demote()
        Log.i(TAG, "DASH -> STATUS")
    }

    fun quit() = dash.quit()

    override fun stop() {
        dash.stop()
        status.stop()
    }

    private companion object {
        const val TAG = "Pillion"
        const val STALL_MS = 3000L
    }
}
