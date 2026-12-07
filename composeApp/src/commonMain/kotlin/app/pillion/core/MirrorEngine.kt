package app.pillion.core

import app.pillion.protocol.FRAME_TYPE_PHONE
import app.pillion.protocol.NaviLiteCodec
import app.pillion.protocol.PDT_POINTER
import app.pillion.protocol.PDT_VALUE
import app.pillion.protocol.ServiceType
import kotlin.concurrent.Volatile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Orchestrates a mirroring session: connect -> handshake -> stream screen frames -> report state.
 * Depends only on [ByteChannel] and [ScreenSource] (DIP) — knows nothing about RFCOMM, EASession,
 * MediaProjection or ReplayKit, so the same engine drives both platforms.
 */
class MirrorEngine(
    private val channel: ByteChannel,
    private val screen: ScreenSource,
    private val maxFps: Int = 15,
    private val imageType: Int = 3, // NAVIGATION_EXPANDED
    // VD can start before the bike is powered on; MediaProjection keeps fail-fast semantics.
    private val retryInitialConnection: Boolean = false,
) {
    private val _state = MutableStateFlow<MirrorState>(MirrorState.Idle)
    val state: StateFlow<MirrorState> = _state.asStateFlow()

    private val minIntervalMs: Long = if (maxFps in 1..59) 1000L / maxFps else 0L
    private var job: Job? = null
    @Volatile private var running = false
    @Volatile private var lastFrameKb = 0
    private var seq = 1

    fun start(scope: CoroutineScope) {
        if (job != null) return
        running = true
        _state.value = MirrorState.Connecting
        job = scope.launch(Dispatchers.Default) {
            try {
                // Start capture FIRST: a MediaProjection token goes stale if the virtual display
                // isn't created promptly, so we must not defer it behind the Bluetooth handshake.
                Logger.d("session: starting screen capture")
                screen.start()
                // Reconnect loop: the dash can drop the Bluetooth link on its own (e.g. some dashes
                // terminate it when the phone locks — HCI peer-terminated), which breaks the RFCOMM
                // write mid-stream. Rather than failing the whole session, re-open + re-handshake and
                // resume, so a drop is a brief reconnect instead of a dead session. Only stop() ends it.
                var connectedOnce = false
                var initialFailures = 0
                while (running) {
                    try {
                        _state.value = MirrorState.Connecting
                        if (!running) break
                        Logger.d("session: connecting transport")
                        channel.open()
                        // Stop may arrive while a blocking RFCOMM connect is in progress.
                        // Never start a handshake on a transport opened after shutdown.
                        if (!running) break
                        val reader = FrameReader(channel)
                        Logger.d("session: handshake")
                        val dashSize = performHandshakeWithTimeout(reader)
                        if (!running) break
                        Logger.d("session: dash size ${dashSize.width}x${dashSize.height}")
                        screen.resizeOutput(dashSize.width, dashSize.height)
                        if (!connectedOnce && initialFailures > 0) {
                            Logger.d("session: CCU connected after $initialFailures initial failure(s)")
                        }
                        connectedOnce = true
                        seq = 1 // fresh sequence per (re)connect, matching a new session
                        Logger.d("session: streaming")
                        streamLoop(reader)
                    } catch (t: Throwable) {
                        if (!running) break
                        if (!connectedOnce && !retryInitialConnection) {
                            throw t // normal mirror: first failure remains fatal
                        }
                        if (!connectedOnce) {
                            initialFailures++
                            // An unpowered bike is expected in VD mode. Log the transition once,
                            // then only occasional milestones rather than every failed dial.
                            if (initialFailures == 1 || initialFailures % 10 == 0) {
                                Logger.d("session: waiting for CCU (initial attempt $initialFailures failed: ${t::class.simpleName})")
                            }
                        } else {
                            Logger.e("session dropped; reconnecting in ${RECONNECT_DELAY_MS}ms", t)
                        }
                        runCatching { channel.close() }
                        // Stop must end a pending initial-connect wait without a long join.
                        var remaining = RECONNECT_DELAY_MS
                        while (running && remaining > 0) {
                            val step = minOf(100L, remaining)
                            sleepMs(step)
                            remaining -= step
                        }
                    }
                }
            } catch (t: Throwable) {
                Logger.e("session failed", t)
                if (running) _state.value = MirrorState.Error(t.message ?: "connection lost")
            } finally {
                running = false
                runCatching { screen.stop() }
                runCatching { channel.close() }
            }
        }
    }

    /**
     * FrameReader uses blocking socket reads, so a coroutine timeout cannot interrupt
     * a missing ESN_UPDATE / SEC_DATA response. Close RFCOMM from an independent timer:
     * this unblocks read(), allowing the existing reconnect loop to retry authentication.
     */
    private suspend fun performHandshakeWithTimeout(reader: FrameReader): DashSize = coroutineScope {
        val watchdog = launch(Dispatchers.Default) {
            delay(HANDSHAKE_TIMEOUT_MS)
            if (running) {
                Logger.e("session: HANDSHAKE_TIMEOUT after ${HANDSHAKE_TIMEOUT_MS}ms; reconnecting")
                runCatching { channel.close() }
            }
        }
        try {
            Handshake(channel, reader).perform()
        } finally {
            watchdog.cancel()
        }
    }

    fun stop() {
        running = false
        runCatching { channel.close() } // unblocks the blocking reader
        job = null
        _state.value = MirrorState.Idle
    }

    private suspend fun streamLoop(reader: FrameReader) = coroutineScope {
        // FrameReader.next() is blocking I/O: a coroutine timeout around it would not interrupt
        // the read. Keep a single dedicated reader and let the sender time out on its channel.
        val incomingFrames = Channel<NaviFrameView>(Channel.BUFFERED)
        val receiver = launch(ioDispatcher) {
            try {
                while (running && isActive) incomingFrames.send(reader.next())
            } catch (t: Throwable) {
                if (running) incomingFrames.close(t)
            } finally {
                incomingFrames.close()
            }
        }
        try {
        // Stop-and-wait: send the freshest frame, then block on its IMAGE_ACK before sending the
        // next, so exactly one frame is ever on the link. A sliding window (sending N+1 before N's
        // ACK returns) buffered a frame ahead and added a whole round-trip of latency on slower
        // dashes — visible as constant lag regardless of fps — which isn't worth the peak throughput.
        var lastSend = 0L
        var waitedForFrame = false
        var acks = 0
        var windowStart = nowMs()
        var ackMsTotal = 0L
        var ackMsMax = 0L
        var consecutiveTimeouts = 0

        var lastSnapshot = NavigationSnapshot()
        var lastNavSyncMs = 0L
        var lastManoeuvreKey: String? = null
        var manoeuvreIndex = 0
        dashRequestedContent = false
        mapPaused = false

        while (running) {
            val currentNav = NavigationState.snapshot.value
            val nowNavMs = nowMs()
            val navChanged = currentNav != lastSnapshot
            val periodicRefresh = currentNav.active && (nowNavMs - lastNavSyncMs >= 2000L)
            val dashAsked = dashRequestedContent
            dashRequestedContent = false
            if (currentNav.active && (!lastSnapshot.active || dashAsked)) {
                // StreetCross: a route calculation 0 -> 100 % -> done, then "navigating". The dash
                // only fills its left turn panel for a route it has seen start.
                Logger.d("session: route start (dashAsked=$dashAsked)")
                for (p in intArrayOf(0, 100, 0xff)) {
                    channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.ROUTE_CALC_PROGRESS, PDT_VALUE, byteArrayOf(p.toByte(), 0)))
                }
                channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.NAV_STATUS, PDT_VALUE, byteArrayOf(1, 0)))
                channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.VIA_POINT_COUNT, PDT_VALUE, NavigationSnapshot.u16(0)))
                lastManoeuvreKey = null
            }
            if (currentNav.active && currentNav.manoeuvreKey != lastManoeuvreKey) {
                // Google Maps only exposes the next turn, so the list is one row; its index advances
                // per manoeuvre, matching StreetCross's window starting at the active turn.
                if (lastManoeuvreKey != null) manoeuvreIndex++
                lastManoeuvreKey = currentNav.manoeuvreKey
                Logger.d("session: turn list index=$manoeuvreIndex icon=${currentNav.turnIcon} text='${currentNav.nextRoadName}'")
                channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.TBT_LIST, PDT_POINTER, NavigationSnapshot.u16(1) + byteArrayOf(0)))
                channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.TBT_LIST_DATA, PDT_POINTER, currentNav.packTurnListItem(manoeuvreIndex)))
                channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.ACTIVE_TBT_INDEX, PDT_VALUE, NavigationSnapshot.u16(manoeuvreIndex)))
            }
            if (!currentNav.active) {
                lastManoeuvreKey = null
                manoeuvreIndex = 0
            }
            if (navChanged || periodicRefresh) {
                if (navChanged) Logger.d("session: sending nav active=${currentNav.active} banner='${currentNav.bannerText}'")
                if (currentNav.active != lastSnapshot.active || periodicRefresh) {
                    val navStatus = if (currentNav.active) byteArrayOf(1, 0) else byteArrayOf(0, 0)
                    channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.NAV_STATUS, PDT_VALUE, navStatus))
                    if (currentNav.active) {
                        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.VIA_POINT_COUNT, PDT_VALUE, byteArrayOf(0, 0)))
                    }
                }
                if (currentNav.active) {
                    val roadText = currentNav.bannerText.ifEmpty { currentNav.nextRoadName }
                    if (roadText.isNotEmpty()) {
                        val roadBytes = roadText.encodeToByteArray().take(64).toByteArray()
                        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.CUR_ROAD_NAME, PDT_POINTER, roadBytes))
                    }
                    currentNav.packEta()?.let { etaBytes ->
                        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.ETA, PDT_POINTER, etaBytes))
                    }
                    channel.write(
                        NaviLiteCodec.build(
                            FRAME_TYPE_PHONE,
                            ServiceType.NAVIGATION_INFO,
                            PDT_POINTER,
                            currentNav.packNavigationInfo(nowNavMs),
                        ),
                    )
                    lastNavSyncMs = nowNavMs
                }
                lastSnapshot = currentNav
            }

            if (mapPaused) {
                // The dash asked for the map to stop (another dash screen is showing). Streaming on
                // regardless is what preceded the link dropping; keep reading until it asks again.
                while (true) onDashMessage(incomingFrames.tryReceive().getOrNull() ?: break)
                if (incomingFrames.isClosedForReceive) incomingFrames.receive() // surfaces the link error
                sleepMs(50)
                continue
            }

            val jpeg = screen.latestFrame()
            if (jpeg == null) {
                if (!waitedForFrame) {
                    Logger.d("session: waiting for first screen frame")
                    waitedForFrame = true
                }
                sleepMs(15)
                continue
            }
            if (minIntervalMs > 0L) {
                val wait = minIntervalMs - (nowMs() - lastSend)
                if (wait > 0L) sleepMs(wait)
            }
            val sentAt = nowMs()
            lastSend = sentAt
            val sentSeq = seq and 0xffff
            sendImage(jpeg)
            lastFrameKb = jpeg.size / 1024
            if (seq == 2) Logger.d("session: first image sent (${jpeg.size} bytes)")
            // Match only this image's ACK. A late or malformed ACK must not unblock a later image,
            // and unrelated messages must not restart the 2-second deadline.
            val acknowledged = awaitImageAck(
                incomingFrames,
                sentSeq,
                ACK_TIMEOUT_MS,
                onIgnoredAck = { ignored ->
                    Logger.d("session: ignoring IMAGE_ACK expected=$sentSeq actual=${ignored ?: "malformed"}")
                },
                onOtherFrame = ::onDashMessage,
            )
            if (!running) break
            if (!acknowledged) {
                consecutiveTimeouts++
                if (consecutiveTimeouts == 1 || consecutiveTimeouts % 10 == 0) {
                    Logger.e("session: IMAGE_ACK_TIMEOUT seq=$sentSeq after ${ACK_TIMEOUT_MS}ms (consecutive=$consecutiveTimeouts)")
                }
                continue // Send the freshest image without reopening a healthy RFCOMM link.
            }
            if (consecutiveTimeouts > 0) {
                Logger.d("session: IMAGE_ACK recovered seq=$sentSeq after $consecutiveTimeouts timeout(s)")
                consecutiveTimeouts = 0
            }
            val ackMs = nowMs() - sentAt
            ackMsTotal += ackMs
            if (ackMs > ackMsMax) ackMsMax = ackMs
            acks++
            val elapsed = nowMs() - windowStart
            if (elapsed >= 1000) {
                val avgAckMs = if (acks > 0) ackMsTotal / acks else 0L
                Logger.d("session: $acks fps, $lastFrameKb KB/frame, ack ${avgAckMs}ms avg/${ackMsMax}ms max")
                _state.value = MirrorState.Streaming(acks * 1000.0 / elapsed, lastFrameKb)
                acks = 0
                ackMsTotal = 0L
                ackMsMax = 0L
                windowStart = nowMs()
            }
        }
        } finally {
            // Closing the transport is essential: cancelling a coroutine alone cannot unblock
            // a socket InputStream.read() on all Android Bluetooth implementations.
            runCatching { channel.close() }
            receiver.cancel()
            incomingFrames.cancel()
        }
    }

    /** Set when the dash asks for the map or turn list; StreetCross answers with a route start. */
    @Volatile private var dashRequestedContent = false

    /** True between the dash's stop-map and start-map requests; no images are sent meanwhile. */
    @Volatile private var mapPaused = false

    private fun onDashMessage(frame: NaviFrameView) {
        val contentType = frame.payload.firstOrNull()?.toInt()?.and(0xff)
        when (frame.serviceType) {
            ServiceType.START_CONTENT_REQUEST -> {
                Logger.d("session: dash requests content type=$contentType")
                if (contentType == 1 || contentType == 2) dashRequestedContent = true
                if (contentType == 1 && mapPaused) {
                    Logger.d("session: map resumed")
                    mapPaused = false
                }
            }
            ServiceType.STOP_CONTENT_REQUEST -> {
                Logger.d("session: dash stops content type=$contentType")
                if (contentType == 1 && !mapPaused) {
                    mapPaused = true
                    channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE_STOPPED, PDT_VALUE, ByteArray(0)))
                }
            }
            VEHICLE_SPEED -> Unit // several per second; not useful in the log
            else -> Logger.d("session: dash message service=${frame.serviceType} size=${frame.payload.size}")
        }
    }

    private fun sendImage(jpeg: ByteArray) {
        val payload = ByteArray(3 + jpeg.size)
        // Match StreetCross LinkCardMapUpdateService: send IMAGE_NAVIGATION (0) while actively
        // navigating so the MT-07 dash opens the native left 120px turn-by-turn card and shifts
        // the 480x240 map flush right; use configured imageType (default Expanded 3) when idle.
        val nav = NavigationState.snapshot.value
        val effectiveImageType = if (nav.active) 0 else imageType
        // StreetCross re-sends the turn info ahead of every map frame on this dash generation
        // (LinkCardMapUpdateService); sent only every few seconds, the left panel stays blank.
        if (nav.active) {
            channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.NAVIGATION_INFO, PDT_POINTER, nav.packNavigationInfo(nowMs())))
        }
        payload[0] = effectiveImageType.toByte()
        payload[1] = (seq and 0xff).toByte()
        payload[2] = ((seq ushr 8) and 0xff).toByte()
        jpeg.copyInto(payload, 3)
        seq++
        channel.write(NaviLiteCodec.build(FRAME_TYPE_PHONE, ServiceType.IMAGE, PDT_POINTER, payload))
    }

    private companion object {
        /** Wait between a dropped link and a reconnect attempt (the dash needs a moment to settle). */
        const val RECONNECT_DELAY_MS = 1500L
        const val HANDSHAKE_TIMEOUT_MS = 5000L
        const val ACK_TIMEOUT_MS = 2000L
        const val VEHICLE_SPEED = 65
    }
}

/** Returns only for the expected IMAGE_ACK or its deadline; closed transports propagate to reconnect. */
internal suspend fun awaitImageAck(
    incomingFrames: ReceiveChannel<NaviFrameView>,
    expectedSeq: Int,
    timeoutMs: Long,
    onIgnoredAck: (Int?) -> Unit = {},
    onOtherFrame: (NaviFrameView) -> Unit = {},
): Boolean = withTimeoutOrNull(timeoutMs) {
    var matched = false
    while (!matched) {
        val incoming = incomingFrames.receiveCatching().getOrThrow()
        if (incoming.serviceType == ServiceType.IMAGE_ACK) {
            val actual = imageAckSequence(incoming.payload)
            if (actual == expectedSeq) matched = true else onIgnoredAck(actual)
        } else {
            onOtherFrame(incoming)
        }
    }
    matched
} == true

/** IMAGE_ACK echoes the JPEG's 16-bit little-endian sequence number. */
internal fun imageAckSequence(payload: ByteArray): Int? =
    if (payload.size >= 2) (payload[0].toInt() and 0xff) or ((payload[1].toInt() and 0xff) shl 8)
    else null
