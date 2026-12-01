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
)

sealed interface TgConnectResult {
    data class Connected(
        val connection: TgUpstreamConnection,
        val attempts: List<TgTransportAttempt>,
    ) : TgConnectResult

    data class Failed(
        val reason: String,
        val attempts: List<TgTransportAttempt>,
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
) {
    private val directWsBlockedUntil = java.util.concurrent.ConcurrentHashMap<Int, Long>()

    fun connect(
        dcIdx: Int,
        isMediaDc: Boolean,
        h2MediaEnabled: Boolean,
    ): TgConnectResult {
        val attempts = mutableListOf<TgTransportAttempt>()

        if (isMediaDc && h2MediaEnabled && h2MediaConnector != null && !cfBalancer.isEmpty()) {
            val maxH2Tries = cfBalancer.snapshotAvailableCount().coerceIn(1, MAX_H2_ATTEMPTS)
            repeat(maxH2Tries) {
                val h2Domain = cfBalancer.nextAvailable() ?: return@repeat
                val conn = tryAttempt(TgTransportKind.H2_MEDIA, attempts) {
                    h2MediaConnector.connect(dcIdx, h2Domain)
                }
                if (conn != null) {
                    cfBalancer.markSuccess(h2Domain)
                    return TgConnectResult.Connected(conn, attempts)
                }
                // Do NOT put h2Domain into CF_WS cooldown on H2_MEDIA failure:
                // an edge that lacks H2 can still serve CF_WS cleanly.
            }
        }

        val now = clockMs()
        val directWsAllowed = now >= (directWsBlockedUntil[dcIdx] ?: 0L)
        if (directWsConnector != null && directWsAllowed) {
            tryAttempt(TgTransportKind.DIRECT_WS, attempts) {
                directWsConnector.connect(dcIdx, null)
            }?.let { conn ->
                directWsBlockedUntil.remove(dcIdx)
                return TgConnectResult.Connected(conn, attempts)
            }
            if (directWsCooldownMs > 0L) {
                directWsBlockedUntil[dcIdx] = clockMs() + directWsCooldownMs
            }
        }

        if (cfWsConnector != null && !cfBalancer.isEmpty()) {
            val maxCfTries = cfBalancer.snapshotAvailableCount().coerceAtLeast(1)
            repeat(maxCfTries) {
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

        if (directTcpConnector != null) {
            tryAttempt(TgTransportKind.DIRECT_TCP, attempts) {
                directTcpConnector.connect(dcIdx, null)
            }?.let { conn ->
                return TgConnectResult.Connected(conn, attempts)
            }
        }

        val summary = if (attempts.isEmpty()) {
            "Нет доступных TG-транспортов"
        } else {
            attempts.joinToString(" | ") { "${it.kind}: ${it.error ?: "failed"}" }
        }
        return TgConnectResult.Failed(reason = summary, attempts = attempts)
    }

    private fun tryAttempt(
        kind: TgTransportKind,
        attempts: MutableList<TgTransportAttempt>,
        block: () -> TgUpstreamConnection,
    ): TgUpstreamConnection? {
        return try {
            val conn = block()
            attempts += TgTransportAttempt(kind = kind, succeeded = true)
            conn
        } catch (failure: Exception) {
            val safeError = TgLogCensor.censor(
                failure.message ?: failure.javaClass.simpleName,
                secrets = secretsToCensor,
                sensitiveDomains = sensitiveDomains,
            )
            attempts += TgTransportAttempt(kind = kind, succeeded = false, error = safeError)
            null
        }
    }

    companion object {
        const val DEFAULT_DIRECT_WS_COOLDOWN_MS: Long = 60_000L
        private const val MAX_H2_ATTEMPTS: Int = 3
    }
}
