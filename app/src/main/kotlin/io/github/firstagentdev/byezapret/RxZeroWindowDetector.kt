package io.github.firstagentdev.byezapret

/** Silence classification of an rx-zero window (ADR §8.4) — never a proven stall. */
internal enum class SilenceClass { NO_TRAFFIC, TX_WITHOUT_RX, OTHER_QUIESCENT }

internal enum class RxZeroPhase { STARTED, ENDED }

/**
 * Why an open rx-zero window was closed without traffic resuming (F6, CT-I06-1.6):
 * `GAP` = sampler torn down by a switch/scheduling/segment/stop gap or lifecycle reset,
 * `REBASE` = HEV counter rebase (fini() / engine-only switch).
 */
internal enum class RxZeroVoidReason { GAP, REBASE }

/** Edge-only rx-zero window event: one STARTED, one ENDED, never a per-tick repeat. */
internal data class RxZeroWindowEvent(
    val phase: RxZeroPhase,
    val silenceClass: SilenceClass,
    val startedAtMs: Long,
    val endedAtMs: Long? = null,
    val zeroIntervals: Int,
    /** Non-null only on a voided close — pairs a STARTED that never saw traffic resume. */
    val voided: RxZeroVoidReason? = null,
)

/**
 * CT-I06-1.6: rx-zero requires 3 consecutive zero-rx intervals after the baseline.
 *
 * - `NO_TRAFFIC`: no tx and no rx at all (idle/screen-off/playback pause).
 * - `TX_WITHOUT_RX`: tx bytes flow but rx stays zero.
 * - `OTHER_QUIESCENT`: packets without bytes (or any other quiet shape).
 *
 * A scheduling/switch gap resets the streak; the detector never stalls, restarts,
 * switches or votes — it only labels silence.
 */
internal class RxZeroWindowDetector {
    private var baselined = false
    private var zeroStreak = 0
    private var windowOpen = false
    private var windowClass: SilenceClass = SilenceClass.NO_TRAFFIC
    private var windowStartedAtMs = 0L

    /** Marks an explicit sampler baseline without counting it as a traffic interval. */
    @Synchronized
    fun onBaseline() {
        baselined = true
        zeroStreak = 0
    }

    @Synchronized
    fun onSample(delta: HevTelemetryDelta, nowMs: Long): RxZeroWindowEvent? {
        if (delta.rebasedFields.isNotEmpty()) {
            baselined = true
            zeroStreak = 0
            val voided = closeOpenWindow(nowMs, RxZeroVoidReason.REBASE)
            return voided
        }
        if (!baselined) {
            baselined = true
            return null
        }
        // CT-I06-1.6 triggers on RX bytes; packet accounting may advance with zero payload.
        val rxZero = delta.rxBytes == 0L
        if (!rxZero) {
            zeroStreak = 0
            if (windowOpen) {
                windowOpen = false
                return RxZeroWindowEvent(
                    phase = RxZeroPhase.ENDED,
                    silenceClass = windowClass,
                    startedAtMs = windowStartedAtMs,
                    endedAtMs = nowMs,
                    zeroIntervals = 0,
                )
            }
            return null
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

    /**
     * Switch/scheduling/segment/stop gap: the streak is void; samples in the gap are
     * never counted. An OPEN window is closed with a voided ENDED edge (F6).
     */
    @Synchronized
    fun onGap(nowMs: Long): RxZeroWindowEvent? {
        zeroStreak = 0
        baselined = false
        return closeOpenWindow(nowMs, RxZeroVoidReason.GAP)
    }

    @Synchronized
    fun reset(nowMs: Long): RxZeroWindowEvent? {
        val voided = closeOpenWindow(nowMs, RxZeroVoidReason.GAP)
        baselined = false
        zeroStreak = 0
        windowOpen = false
        return voided
    }

    /**
     * Closes an open window without traffic resuming and returns its single voided
     * ENDED edge; `null` when no window was open (never a per-tick repeat).
     */
    private fun closeOpenWindow(nowMs: Long, reason: RxZeroVoidReason): RxZeroWindowEvent? {
        if (!windowOpen) return null
        windowOpen = false
        return RxZeroWindowEvent(
            phase = RxZeroPhase.ENDED,
            silenceClass = windowClass,
            startedAtMs = windowStartedAtMs,
            endedAtMs = nowMs,
            zeroIntervals = 0,
            voided = reason,
        )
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
