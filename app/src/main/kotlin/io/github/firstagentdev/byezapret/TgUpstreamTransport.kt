package io.github.firstagentdev.byezapret

import java.io.Closeable
import java.io.IOException

enum class TgTransportKind {
    H2_MEDIA,
    DIRECT_WS,
    CF_WS,
    DIRECT_TCP,
}

interface TgUpstreamConnection : Closeable {
    val kind: TgTransportKind
    val label: String

    /** Shape-only route class of the established dial (CT-I04-6.1 / INV3: never a domain). */
    val route: TgRouteClass? get() = null

    /**
     * Dials already recorded inside this connector call: preceding failures, and for H2 the
     * successful preflight as well. If the final entry succeeded, the chain adds no synthetic dial.
     */
    val priorAttempts: List<TgTransportAttempt> get() = emptyList()

    /** Duration of the winning dial, excluding earlier dials, when measured by the connector. */
    val dialElapsedMs: Long? get() = null

    /** True once the underlying transport is closed or has observed a terminal failure. */
    val isClosed: Boolean get() = false

    @Throws(IOException::class)
    fun send(data: ByteArray)

    /**
     * Blocks until the next upstream chunk arrives, or returns null on clean EOF / close.
     */
    @Throws(IOException::class)
    fun receive(): ByteArray?
}

fun interface TgUpstreamConnector {
    @Throws(IOException::class)
    fun connect(dcIdx: Int, domain: String?): TgUpstreamConnection
}

data class TgTransportAttempt(
    val kind: TgTransportKind,
    val succeeded: Boolean,
    val error: String? = null,
    /** Wall-clock time spent in this dial (CT-I04-6.1). */
    val elapsedMs: Long = 0L,
    /** Stage that was in progress when the dial ended (CT-I04-6.1). */
    val stage: TgAttemptStage = TgAttemptStage.UNKNOWN,
    /** Shape-only route class of the dial (CT-I04-6.1 / INV3: never a domain). */
    val route: TgRouteClass? = null,
)

sealed interface TgConnectResult {
    data class Connected(
        val connection: TgUpstreamConnection,
        val attempts: List<TgTransportAttempt>,
    ) : TgConnectResult

    data class Failed(
        val reason: String,
        val attempts: List<TgTransportAttempt>,
        /**
         * True when the chain stopped because the local client went away (CT-I04-4.4a / P0.3).
         * Typed so callers never have to pattern-match the human-readable [reason].
         */
        val cancelled: Boolean = false,
    ) : TgConnectResult
}

/**
 * Deterministic per-connection transport fallback chain (CT-I04-2.2 / INV6):
 * - Media DC with H2 enabled: H2_MEDIA -> DIRECT_WS -> CF_WS (via balancer) -> DIRECT_TCP
 * - Main DC (or H2 disabled): DIRECT_WS -> CF_WS (via balancer) -> DIRECT_TCP
 * All error messages are censored via TgLogCensor (INV3).
 */
class TgTransportChain(
    private val h2MediaConnector: TgUpstreamConnector?,
    private val directWsConnector: TgUpstreamConnector?,
    private val cfWsConnector: TgUpstreamConnector?,
    private val directTcpConnector: TgUpstreamConnector?,
    private val cfBalancer: TgDomainBalancer,
    private val secretsToCensor: Collection<String> = emptyList(),
    private val sensitiveDomains: Collection<String> = emptyList(),
    private val directWsCooldownMs: Long = DEFAULT_DIRECT_WS_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val h2Health: TgRouteHealthStore = TgRouteHealthStore(clockMs = clockMs),
    private val skipDirectWsForMedia: Boolean = false,
    private val maxConnectBudgetMs: Long = DEFAULT_MAX_CONNECT_BUDGET_MS,
    /** CZ-25: shape-only text about proven-dead routes; the service writes it to logcat. Never a domain. */
    private val onRouteDecision: ((String) -> Unit)? = null,
    private val routeCooldown: TgRouteCooldown = TgRouteCooldown(clock = clockMs),
) {
    private val directWsBlockedUntil = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val h2DomainCursor = java.util.concurrent.atomic.AtomicInteger(0)
    private val tcpBackoffUntilMs = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val tcpFailureStreak = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    fun resetDirectWsCooldowns() {
        directWsBlockedUntil.clear()
    }

    private fun nextH2Domain(dcIdx: Int): String? {
        val domains = cfBalancer.allDomains()
        if (domains.isEmpty()) return null
        val start = Math.floorMod(h2DomainCursor.getAndIncrement(), domains.size)
        for (offset in domains.indices) {
            val candidate = domains[(start + offset) % domains.size]
            if (h2Health.isAvailable(dcIdx, candidate)) {
                return candidate
            }
        }
        return null
    }

    fun connect(
        dcIdx: Int,
        isMediaDc: Boolean,
        h2MediaEnabled: Boolean,
        isCancelled: () -> Boolean = { false },
    ): TgConnectResult {
        val attempts = mutableListOf<TgTransportAttempt>()
        val connectStartMs = clockMs()
        fun budgetExhausted(): Boolean =
            maxConnectBudgetMs > 0L && (clockMs() - connectStartMs) >= maxConnectBudgetMs

        if (isCancelled()) {
            return TgConnectResult.Failed(reason = CANCELLED_REASON, attempts = attempts, cancelled = true)
        }

        if (isMediaDc && h2MediaEnabled && h2MediaConnector != null && !cfBalancer.isEmpty()) {
            val allCount = cfBalancer.allDomains().size
            val maxH2Tries = allCount.coerceIn(1, MAX_H2_ATTEMPTS)
            repeat(maxH2Tries) {
                if (isCancelled()) {
                    return TgConnectResult.Failed(reason = CANCELLED_REASON, attempts = attempts, cancelled = true)
                }
                if (budgetExhausted()) return@repeat
                val h2Domain = nextH2Domain(dcIdx) ?: return@repeat
                val conn = tryAttempt(TgTransportKind.H2_MEDIA, attempts) {
                    h2MediaConnector.connect(dcIdx, h2Domain)
                }
                if (conn != null) {
                    // CT-I04-4.3a / P0.8: H2 success clears ONLY h2Health, never cfBalancer (CF_WS).
                    h2Health.markSuccess(dcIdx, h2Domain)
                    return TgConnectResult.Connected(conn, attempts)
                } else {
                    // CT-I04-4.3b / CT-I04-2.2: H2 failure cools ONLY h2Health, never cfBalancer.
                    h2Health.markFailure(dcIdx, h2Domain)
                }
            }
        }

        val now = clockMs()
        val directWsKey = "ws:$dcIdx"
        val directWsAllowed = !(isMediaDc && skipDirectWsForMedia) &&
            now >= (directWsBlockedUntil[dcIdx] ?: 0L) &&
            routeCooldown.allow(directWsKey)
        // rc17 (RC14-11): the probe is claimed here, at the dial, not while asking whether a dial is
        // allowed - the query above is used twice (dial + diagnostic) and must stay side-effect free.
        // CT-I07-23.15 (INV9) + adversarial F1 fix: parked by the cooldown alone (not by
        // budget/media-skip/short-block) - one early probe per lease window across this DC's
        // routes. claimEarlyProbeFor consumes the DC slot only when WS is the earliest parked
        // route, so a TCP-earliest target is never burned by this gate. Media DCs probe over WS
        // too (only the explicit media-skip preference excludes it). Only routes that exist
        // (a connector is present) count toward "all parked".
        val dcAbsKey = kotlin.math.abs(dcIdx)
        val wsEarlyKeys = listOf(directWsKey) +
            if (directTcpConnector != null) listOf("tcp:$dcAbsKey") else emptyList()
        val wsEarlyProbe = directWsConnector != null && !directWsAllowed &&
            !skipDirectWsForMedia &&
            now >= (directWsBlockedUntil[dcIdx] ?: 0L) && !budgetExhausted() &&
            routeCooldown.claimEarlyProbeFor(wsEarlyKeys, directWsKey, now)
        if (!directWsAllowed && directWsConnector != null && !routeCooldown.allow(directWsKey) && !wsEarlyProbe) {
            val verdict = routeCooldown.verdict(directWsKey)
            onRouteDecision?.invoke(
                "DIRECT_WS dc=${kotlin.math.abs(dcIdx)} skipped: proven dead after ${verdict.failures} failures, " +
                    "cooling until +${((verdict.coolingUntilMs - now) / 1000).coerceAtLeast(0)}s",
            )
        }
        if ((directWsConnector != null && directWsAllowed) || wsEarlyProbe) {
            val wsProbeClaimed = if (wsEarlyProbe) true else routeCooldown.claimProbe(directWsKey)
            if (wsProbeClaimed && !budgetExhausted()) {
            if (isCancelled()) {
                return TgConnectResult.Failed(reason = CANCELLED_REASON, attempts = attempts, cancelled = true)
            }
            tryAttempt(TgTransportKind.DIRECT_WS, attempts) {
                directWsConnector.connect(dcIdx, null)
            }?.let { conn ->
                directWsBlockedUntil.remove(dcIdx)
                routeCooldown.onSuccess(directWsKey)
                return TgConnectResult.Connected(conn, attempts)
            }
            if (directWsCooldownMs > 0L) {
                directWsBlockedUntil[dcIdx] = clockMs() + directWsCooldownMs
            }
            val wsVerdict = routeCooldown.onFailure(directWsKey)
            if (wsVerdict.proven && !wsEarlyProbe) {
                onRouteDecision?.invoke(
                    "DIRECT_WS dc=${kotlin.math.abs(dcIdx)} proven dead after ${wsVerdict.failures} failures: " +
                        "cooldown ${TgRouteCooldown.COOLDOWN_MS / 1000}s",
                )
            }
            }
        }

        if (cfWsConnector != null && !cfBalancer.isEmpty() && !budgetExhausted()) {
            // CT-I04-4.4b / P0.4: hard cap <= 5 CF_WS attempts per session.
            val maxCfTries = cfBalancer.snapshotAvailableCount().coerceIn(1, MAX_CF_WS_ATTEMPTS)
            repeat(maxCfTries) {
                if (isCancelled()) {
                    return TgConnectResult.Failed(reason = CANCELLED_REASON, attempts = attempts, cancelled = true)
                }
                if (budgetExhausted()) return@repeat
                val cfDomain = cfBalancer.nextAvailable() ?: return@repeat
                val conn = tryAttempt(TgTransportKind.CF_WS, attempts) {
                    cfWsConnector.connect(dcIdx, cfDomain)
                }
                if (conn != null) {
                    cfBalancer.markSuccess(cfDomain)
                    return TgConnectResult.Connected(conn, attempts)
                } else {
                    cfBalancer.markFailure(cfDomain)
                }
            }
        }

        if (directTcpConnector != null && !budgetExhausted()) {
            if (isCancelled()) {
                return TgConnectResult.Failed(reason = CANCELLED_REASON, attempts = attempts, cancelled = true)
            }
            val tcpKey = kotlin.math.abs(dcIdx)
            val tcpCooldownKey = "tcp:$tcpKey"
            val tcpNow = clockMs()
            // CT-I07-23.15 (INV9): parked by the cooldown alone - the DC-wide early probe may
            // land on TCP when WS is unavailable or the probe slot picked TCP as earliest.
            val tcpEarlyKeys = (if (directWsConnector != null) listOf("ws:$dcIdx") else emptyList()) +
                tcpCooldownKey
            val tcpEarlyProbe = !routeCooldown.allow(tcpCooldownKey) &&
                tcpNow >= (tcpBackoffUntilMs[tcpKey] ?: 0L) &&
                routeCooldown.claimEarlyProbeFor(tcpEarlyKeys, tcpCooldownKey, tcpNow)
            if (!routeCooldown.allow(tcpCooldownKey) && !tcpEarlyProbe) {
                val verdict = routeCooldown.verdict(tcpCooldownKey)
                onRouteDecision?.invoke(
                    "DIRECT_TCP dc=$tcpKey skipped: proven dead after ${verdict.failures} failures, " +
                        "cooling until +${((verdict.coolingUntilMs - tcpNow) / 1000).coerceAtLeast(0)}s",
                )
            } else if (tcpEarlyProbe ||
                    (tcpNow >= (tcpBackoffUntilMs[tcpKey] ?: 0L) && routeCooldown.claimProbe(tcpCooldownKey))) {
                val conn = tryAttempt(TgTransportKind.DIRECT_TCP, attempts) {
                    directTcpConnector.connect(dcIdx, null)
                }
                if (conn != null) {
                    tcpFailureStreak.remove(tcpKey)
                    tcpBackoffUntilMs.remove(tcpKey)
                    routeCooldown.onSuccess(tcpCooldownKey)
                    return TgConnectResult.Connected(conn, attempts)
                } else {
                    // CT-I04-4.4c / P0.6: exponential backoff 1s -> 2s -> 4s capped at 30s.
                    val streak = (tcpFailureStreak[tcpKey] ?: 0) + 1
                    tcpFailureStreak[tcpKey] = streak
                    val shift = (streak - 1).coerceAtMost(5)
                    val delayMs = (TCP_BACKOFF_INITIAL_MS shl shift).coerceAtMost(TCP_BACKOFF_MAX_MS)
                    tcpBackoffUntilMs[tcpKey] = clockMs() + delayMs
                    val tcpVerdict = routeCooldown.onFailure(tcpCooldownKey)
                    if (tcpVerdict.proven && !tcpEarlyProbe) {
                        onRouteDecision?.invoke(
                            "DIRECT_TCP dc=$tcpKey proven dead after ${tcpVerdict.failures} failures: " +
                                "cooldown ${TgRouteCooldown.COOLDOWN_MS / 1000}s",
                        )
                    }
                }
            }
        }

        val summary = if (attempts.isEmpty()) {
            "Нет доступных TG-транспортов"
        } else {
            attempts.joinToString(" | ") {
                "${it.kind}/${it.route?.name ?: "-"}/${it.stage.name}/${it.elapsedMs}ms: ${it.error ?: "failed"}"
            }
        }
        return TgConnectResult.Failed(reason = summary, attempts = attempts)
    }

    private fun censorError(raw: String): String = TgLogCensor.censor(
        raw,
        secrets = secretsToCensor,
        sensitiveDomains = sensitiveDomains,
    )

    private fun tryAttempt(
        kind: TgTransportKind,
        attempts: MutableList<TgTransportAttempt>,
        block: () -> TgUpstreamConnection,
    ): TgUpstreamConnection? {
        val startedNs = System.nanoTime()
        return try {
            val conn = block()
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            // CT-I04-6.1: dials that failed inside the same connector call (media host A, scheme A)
            // are kept so the log shows where the setup time went, not just the winning dial.
            attempts += conn.priorAttempts.map { it.copy(error = it.error?.let(::censorError)) }
            if (conn.priorAttempts.lastOrNull()?.succeeded != true) attempts += TgTransportAttempt(
                kind = kind,
                succeeded = true,
                elapsedMs = conn.dialElapsedMs ?: (elapsedMs - conn.priorAttempts.sumOf { it.elapsedMs }).coerceAtLeast(0L),
                stage = TgAttemptStage.READY,
                route = conn.route,
            )
            conn
        } catch (failure: Exception) {
            val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000L
            val detail = failure as? TgAttemptDetail
            val subAttempts = detail?.subAttempts.orEmpty()
            if (subAttempts.isNotEmpty()) {
                attempts += subAttempts.map { it.copy(error = it.error?.let(::censorError)) }
            } else {
                attempts += TgTransportAttempt(
                    kind = kind,
                    succeeded = false,
                    error = censorError(failure.message ?: failure.javaClass.simpleName),
                    elapsedMs = elapsedMs,
                    stage = detail?.attemptStage ?: classifyFailureStage(failure),
                    route = detail?.attemptRoute,
                )
            }
            null
        }
    }

    companion object {
        const val DEFAULT_DIRECT_WS_COOLDOWN_MS: Long = 60_000L
        const val DEFAULT_MAX_CONNECT_BUDGET_MS: Long = 35_000L
        const val MAX_H2_ATTEMPTS: Int = 3
        const val MAX_CF_WS_ATTEMPTS: Int = 5
        const val TCP_BACKOFF_INITIAL_MS: Long = 1_000L
        const val TCP_BACKOFF_MAX_MS: Long = 30_000L
        const val CANCELLED_REASON: String = "cancelled: client gone"
    }
}
