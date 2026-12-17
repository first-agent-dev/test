package io.github.firstagentdev.byezapret

/** Silence classification of an rx-zero window (ADR §8.4) — never a proven stall. */
internal enum class SilenceClass { NO_TRAFFIC, TX_WITHOUT_RX, OTHER_QUIESCENT }

internal enum class RxZeroPhase { STARTED, ENDED }

/** A discontinuity closes, but does not complete, a previously observed silence window. */
internal enum class RxZeroWindowVoidReason { GAP, REBASE, RESET }

/** Edge-only rx-zero window event: one STARTED, one ENDED, never a per-tick repeat. */
internal data class RxZeroWindowEvent(
    val phase: RxZeroPhase,
    val silenceClass: SilenceClass,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val zeroIntervals: Int,
    val voided: RxZeroWindowVoidReason? = null,
)

/** Builds either edge with the per-window identity and only allowlisted typed payload. */
internal fun rxZeroWindowTelemetryEvent(
    event: RxZeroWindowEvent,
    runId: Long,
    segmentId: Long,
    txId: String,
    timestampMs: Long,
): TelemetryEvent {
    val payload = buildMap {
        put("silenceClass", event.silenceClass.name)
        put("intervalCount", event.zeroIntervals.toString())
        event.voided?.let { put("voided", it.name) }
    }
    return TelemetryEvent(
        type = if (event.phase == RxZeroPhase.STARTED) {
            TelemetryEventType.RX_ZERO_WINDOW_STARTED
        } else {
            TelemetryEventType.RX_ZERO_WINDOW_ENDED
        },
        timestampMs = timestampMs,
        runId = runId,
        txId = txId,
        segmentId = segmentId,
        phase = event.phase.name,
        payload = payload,
    )
}

/**
 * CT-I06-1.6: rx-zero requires 3 consecutive zero-rx intervals after the baseline.
 *
 * - `NO_TRAFFIC`: no tx and no rx at all (idle/screen-off/playback pause).
 * - `TX_WITHOUT_RX`: tx bytes flow but rx stays zero.
 * - `OTHER_QUIESCENT`: packets without bytes (or any other quiet shape).
 *
 * A gap, rebase, or lifecycle reset voids the streak and closes an open window; the
 * detector never stalls, restarts, switches or votes — it only labels silence.
 */
internal class RxZeroWindowDetector {
    private var baselined = false
    private var zeroStreak = 0
    private var windowOpen = false
    private var windowClass: SilenceClass = SilenceClass.NO_TRAFFIC
    private var windowStartedAtMs = 0L

    /** Marks an explicit sampler baseline without counting it as a traffic interval. */
    @Synchronized
    fun onBaseline(nowMs: Long): RxZeroWindowEvent? {
        val ended = closeWindow(nowMs, RxZeroWindowVoidReason.RESET)
        baselined = true
        zeroStreak = 0
        return ended
    }

    @Synchronized
    fun onSample(delta: HevTelemetryDelta, nowMs: Long): RxZeroWindowEvent? {
        if (delta.rebasedFields.isNotEmpty()) {
            val ended = closeWindow(nowMs, RxZeroWindowVoidReason.REBASE)
            baselined = true
            zeroStreak = 0
            return ended
        }
        if (!baselined) {
            baselined = true
            return null
        }
        // CT-I06-1.6 triggers on RX bytes; packet accounting may advance with zero payload.
        val rxZero = delta.rxBytes == 0L
        if (!rxZero) {
            val ended = if (windowOpen) {
                RxZeroWindowEvent(
                    phase = RxZeroPhase.ENDED,
                    silenceClass = windowClass,
                    startedAtMs = windowStartedAtMs,
                    endedAtMs = nowMs,
                    zeroIntervals = zeroStreak,
                )
            } else {
                null
            }
            zeroStreak = 0
            windowOpen = false
            return ended
        }
        zeroStreak += 1
        if (windowOpen) return null
        if (zeroStreak < REQUIRED_INTERVALS) return null
        windowOpen = true
        windowClass = classify(delta)
        windowStartedAtMs = nowMs
        return RxZeroWindowEvent(
            phase = RxZeroPhase.STARTED,
            silenceClass = windowClass,
            startedAtMs = nowMs,
            zeroIntervals = zeroStreak,
        )
    }

    /** Switch/scheduling gap: close an open window as voided; samples in the gap never count. */
    @Synchronized
    fun onGap(nowMs: Long): RxZeroWindowEvent? {
        val ended = closeWindow(nowMs, RxZeroWindowVoidReason.GAP)
        zeroStreak = 0
        baselined = false
        return ended
    }

    /** Lifecycle reset is also a discontinuity, so it cannot leave a dangling STARTED. */
    @Synchronized
    fun reset(nowMs: Long): RxZeroWindowEvent? {
        val ended = closeWindow(nowMs, RxZeroWindowVoidReason.RESET)
        baselined = false
        zeroStreak = 0
        return ended
    }

    private fun closeWindow(nowMs: Long, voided: RxZeroWindowVoidReason): RxZeroWindowEvent? {
        if (!windowOpen) return null
        windowOpen = false
        val ended = RxZeroWindowEvent(
            phase = RxZeroPhase.ENDED,
            silenceClass = windowClass,
            startedAtMs = windowStartedAtMs,
            endedAtMs = nowMs,
            zeroIntervals = zeroStreak,
            voided = voided,
        )
        zeroStreak = 0
        return ended
    }

    private fun classify(delta: HevTelemetryDelta): SilenceClass = when {
        delta.txBytes > 0L -> SilenceClass.TX_WITHOUT_RX
        delta.txPackets == 0L && delta.rxPackets == 0L -> SilenceClass.NO_TRAFFIC
        else -> SilenceClass.OTHER_QUIESCENT
    }

    companion object {
        const val REQUIRED_INTERVALS = 3
    }
}
