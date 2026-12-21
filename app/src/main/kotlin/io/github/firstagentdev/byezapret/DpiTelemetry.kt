package io.github.firstagentdev.byezapret

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Process-local owner for the bounded journal, callback-only BASIC_V1 network context
 * and clean segment lifecycle. It cannot issue runtime commands; network evidence is
 * telemetry-only and never changes Start/Next/VPN/feedback admission.
 */
internal fun acceptedUserVoteEvent(
    runId: Long,
    group: String,
    vote: FeedbackVote,
    outcome: FeedbackToggleOutcome,
    configAlias: String,
    timestampMs: Long,
    txId: String,
): TelemetryEvent = TelemetryEvent(
    type = TelemetryEventType.USER_VOTE,
    timestampMs = timestampMs,
    txId = txId,
    runId = runId,
    phase = "VOTE",
    payload = mapOf(
        "voteKind" to if (outcome.kind == FeedbackToggleKind.CLEARED) "CLEARED" else vote.name,
        "mutation" to outcome.kind.name,
        "group" to group,
        "configAlias" to configAlias,
    ),
)

/**
 * Task 2026-12-21: one shade Next admission verdict as a diagnostics row. Claims are
 * debug-grade tap feedback — they belong to the journal («пишется в диагностику»),
 * never to the notification or the Activity status line. Each verdict is its own fact
 * (fresh txId), payload carries enum names only.
 */
internal fun nextAdmissionEvent(
    admission: NextAdmission,
    runId: Long,
    timestampMs: Long,
): TelemetryEvent = TelemetryEvent(
    type = TelemetryEventType.NEXT_ADMISSION,
    timestampMs = timestampMs,
    runId = runId.takeIf { it > 0L },
    txId = "admit-$timestampMs-${admission.hashCode().toString(16)}",
    phase = when (admission) {
        is NextAdmission.Accepted -> "ACCEPTED"
        is NextAdmission.Busy -> "BUSY"
        is NextAdmission.NotReady -> "NOT_READY"
        NextAdmission.StaleAction -> "STALE"
    },
    payload = when (admission) {
        is NextAdmission.Busy -> mapOf("admissionReason" to admission.reason.name)
        is NextAdmission.NotReady -> mapOf("admissionReason" to admission.reason.name)
        else -> emptyMap()
    },
)

internal object DpiTelemetry : TelemetryRuntimePort {
    @Volatile private var journal: DpiTelemetryJournal? = null
    @Volatile private var appContext: Context? = null
    private val callbackRegistered = AtomicBoolean(false)
    private val recoveryReported = AtomicBoolean(false)
    private val networkTracker = NetworkSessionTracker()
    private val segments = TelemetrySegmentCoordinator()
    @Volatile private var tunnelEpoch: TunnelEpoch? = null

    fun sink(context: Context): DpiTelemetryJournal {
        journal?.let { ensureNetworkCallback(context); return it }
        val created = synchronized(this) {
            journal ?: DpiTelemetryJournal(
                persistence = FileTelemetryPersistence(
                    File(context.applicationContext.noBackupFilesDir, DPI_TELEMETRY_FILE_NAME),
                ),
            ).also { journal = it }
        }
        ensureNetworkCallback(context)
        if (created.health().recovered && recoveryReported.compareAndSet(false, true)) {
            created.offer(
                TelemetryEvent(
                    type = TelemetryEventType.JOURNAL_RECOVERED,
                    timestampMs = System.currentTimeMillis(),
                    phase = "JOURNAL_RECOVERED",
                ),
            )
        }
        return created
    }

    private fun ensureNetworkCallback(context: Context) {
        appContext = context.applicationContext
        if (!callbackRegistered.compareAndSet(false, true)) return
        val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                onNetworkResult(networkTracker.onAvailable(network.toString(), android.os.SystemClock.elapsedRealtime()))
            }

            override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                val transports = buildSet {
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) add(NetworkTransportKind.WIFI)
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) add(NetworkTransportKind.CELLULAR)
                    if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) add(NetworkTransportKind.VPN)
                }
                onNetworkResult(
                    networkTracker.onCapabilitiesChanged(
                        networkKey = network.toString(),
                        transports = transports,
                        validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                        captivePortal = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL),
                        metered = null,
                    ),
                )
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                onNetworkResult(networkTracker.onLinkPropertiesChanged(network.toString(), android.os.SystemClock.elapsedRealtime()))
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                onNetworkResult(networkTracker.onBlockedStatusChanged(network.toString(), blocked))
            }

            override fun onLost(network: Network) {
                onNetworkResult(networkTracker.onLost(network.toString(), android.os.SystemClock.elapsedRealtime()))
            }
        }
        try {
            manager.registerDefaultNetworkCallback(callback, Handler(Looper.getMainLooper()))
        } catch (failure: RuntimeException) {
            callbackRegistered.set(false)
            // Telemetry is optional. Failure is made visible as degraded coverage, not a
            // production-path failure or a fallback synchronous getter.
            offerHealth("NETWORK_CALLBACK_UNAVAILABLE", networkTracker.epoch)
        }
    }

    private fun onNetworkResult(result: NetworkSessionResult) {
        if (result.transition == NetworkTransition.SESSION_CHANGED || result.transition == NetworkTransition.SESSION_LOST) {
            emitClosed(segments.onNetworkChanged(result.epoch, System.currentTimeMillis()), "NETWORK_CHANGE")
        }
        val context = result.context
        if (context?.isComplete == true) {
            offerHealth("NETWORK_${result.coverage.name}", result.epoch, mapOf("coverage" to result.coverage.name))
            if (result.coverage == NetworkCoverage.ACTIVE) {
                tunnelEpoch?.let { segments.onNetworkSettled(it, result.epoch) }
            }
        }
    }

    override fun onEngineStarting(attribution: EngineAttribution) {
        emitClosed(segments.onRunStarting(attribution), "ENGINE_STARTING")
    }

    override fun onEngineReady(attribution: StableAttribution) {
        val network = networkTracker.context
        val tunnel = tunnelEpoch
        // Attribution commits on every committed READY (ADR §8.3); the clean segment
        // opens only with a complete physical network context AND a live tunnel epoch —
        // otherwise onNetworkSettled/onTunnelReady opens it once the context settles.
        val clean = network?.isComplete == true && network.hasPhysicalUnderlay && tunnel != null
        val closed = segments.onRunReady(
            attribution.engine,
            attribution.dispatchId,
            tunnelEpoch = if (clean) tunnel else null,
            networkEpoch = if (clean) networkTracker.epoch else null,
            nowMs = System.currentTimeMillis(),
        )
        emitClosed(closed, "ENGINE_READY")
    }

    override fun onEngineTerminal(runId: Long, result: String) {
        emitClosed(segments.onRunTerminal(runId), "ENGINE_TERMINAL")
    }

    override fun onSwitchGap(open: Boolean) {
        emitClosed(segments.onSwitchGap(open, System.currentTimeMillis()), if (open) "SWITCH_GAP" else "SWITCH_GAP_CLOSED")
    }

    /** CT-I06-1.5: out-of-band sampler interval (suspend/scheduling gap) seals the open clean segment. */
    fun onSchedulingGap() {
        emitClosed(segments.onSchedulingGap(System.currentTimeMillis()), "SCHEDULING_GAP")
    }

    override fun onTunnelReady(epoch: TunnelEpoch) {
        tunnelEpoch = epoch
        val network = networkTracker.context
        val stable = segments.stableAttribution
        if (network?.isComplete == true && network.hasPhysicalUnderlay && stable != null) {
            segments.onNetworkSettled(epoch, networkTracker.epoch)
        }
    }

    override fun onTunnelLost() {
        tunnelEpoch = null
        emitClosed(segments.onTunnelLost(), "TUNNEL_LOST")
    }

    fun currentSegmentId(): Long? = segments.currentSegmentId()

    fun recordHevDelta(delta: HevTelemetryDelta, expectedSegmentId: Long) {
        segments.recordHevDelta(delta, expectedSegmentId)
    }

    private fun emitClosed(key: TunnelSegmentKey?, reason: String) {
        if (key == null) return
        val totals = segments.takeClosedTotals(key)
        journal?.offer(
            TelemetryEvent(
                type = TelemetryEventType.TUNNEL_SEGMENT_CLOSED,
                timestampMs = System.currentTimeMillis(),
                runId = key.engine?.runId,
                segmentId = key.segmentId,
                phase = "CLOSED",
                payload = mapOf(
                    "result" to reason,
                    "txPackets" to totals.txPackets.toString(),
                    "txBytes" to totals.txBytes.toString(),
                    "rxPackets" to totals.rxPackets.toString(),
                    "rxBytes" to totals.rxBytes.toString(),
                    "sampleCount" to totals.sampleCount.toString(),
                ),
            ),
        )
    }

    private fun offerHealth(phase: String, networkEpoch: Long, payload: Map<String, String> = emptyMap()) {
        val safePhase = phase.takeIf {
            it in setOf("READY", "FAILED", "STARTING", "JOURNAL_RECOVERED", "NETWORK_ACTIVE", "NETWORK_PENDING", "NETWORK_LOST", "NETWORK_UNKNOWN", "NETWORK_CALLBACK_UNAVAILABLE")
        } ?: "FAILED"
        journal?.offer(networkCoverageEvent(safePhase, networkEpoch, System.currentTimeMillis(), payload))
    }

    fun recordAcceptedVote(
        context: Context,
        runId: Long,
        group: String,
        vote: FeedbackVote,
        outcome: FeedbackToggleOutcome,
        configAlias: String,
    ) {
        if (!outcome.persisted) return
        sink(context).offer(
            acceptedUserVoteEvent(
                runId = runId,
                group = group,
                vote = vote,
                outcome = outcome,
                configAlias = configAlias,
                timestampMs = System.currentTimeMillis(),
                txId = java.util.UUID.randomUUID().toString(),
            ),
        )
    }
}
