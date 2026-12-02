package io.github.firstagentdev.byezapret

/**
 * Thread-safe round-robin domain balancer with per-domain failure cooldown (CT-I04-2.2).
 * Pure Kotlin with injectable clock for deterministic JVM TDD.
 */
class TgDomainBalancer(
    domains: List<String>,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val normalizedDomains: List<String> = domains
        .map { it.trim().lowercase() }
        .filter { TgRelayConfigCodec.isValidDomain(it) }
        .distinct()

    private val cooldownUntilMs = HashMap<String, Long>()
    private var cursor: Int = 0

    fun isEmpty(): Boolean = normalizedDomains.isEmpty()

    @Synchronized
    fun nextAvailable(): String? {
        if (normalizedDomains.isEmpty()) return null
        val now = clockMs()
        val count = normalizedDomains.size
        for (attempt in 0 until count) {
            val idx = (cursor + attempt) % count
            val domain = normalizedDomains[idx]
            val blockedUntil = cooldownUntilMs[domain] ?: 0L
            if (now >= blockedUntil) {
                cursor = (idx + 1) % count
                return domain
            }
        }
        return null
    }

    @Synchronized
    fun markFailure(domain: String) {
        val key = domain.trim().lowercase()
        if (key in normalizedDomains) {
            cooldownUntilMs[key] = clockMs() + cooldownMs
        }
    }

    @Synchronized
    fun markSuccess(domain: String) {
        cooldownUntilMs.remove(domain.trim().lowercase())
    }

    @Synchronized
    fun snapshotAvailableCount(): Int {
        val now = clockMs()
        return normalizedDomains.count { domain -> now >= (cooldownUntilMs[domain] ?: 0L) }
    }

    @Synchronized
    fun allDomains(): List<String> = normalizedDomains

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 30_000L
    }
}

/**
 * Isolated per-(dc, domain) 30s cooldown store for H2_MEDIA (CT-I04-4.3a / P0.8).
 * Never shares state with CF_WS TgDomainBalancer so H2 preflight/520 cannot erase or poison CF_WS.
 */
class TgRouteHealthStore(
    private val cooldownMs: Long = TgDomainBalancer.DEFAULT_COOLDOWN_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val blockedUntilMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun key(dcIdx: Int, domain: String): String = "${kotlin.math.abs(dcIdx)}:${domain.trim().lowercase()}"

    fun isAvailable(dcIdx: Int, domain: String): Boolean {
        val until = blockedUntilMs[key(dcIdx, domain)] ?: return true
        return clockMs() >= until
    }

    fun markFailure(dcIdx: Int, domain: String) {
        blockedUntilMs[key(dcIdx, domain)] = clockMs() + cooldownMs
    }

    fun markSuccess(dcIdx: Int, domain: String) {
        blockedUntilMs.remove(key(dcIdx, domain))
    }

    fun isCooled(dcIdx: Int, domain: String): Boolean = !isAvailable(dcIdx, domain)
}

/**
 * Single generation-scoped TLS scheme preference shared by WS and H2 (CT-I04-4.3c / P2.2).
 * Flips ONLY on TLS/route-class failures (e.g. response == null), never on answered HTTP 5xx.
 */
class TgSchemePreference(
    initialPrefersTls: Boolean = true,
) {
    private val prefersTlsFlag = java.util.concurrent.atomic.AtomicBoolean(initialPrefersTls)
    private val generation = java.util.concurrent.atomic.AtomicLong(0L)

    fun prefersTls(): Boolean = prefersTlsFlag.get()

    fun currentGeneration(): Long = generation.get()

    fun onTransportFailure(failedSecure: Boolean, tlsClass: Boolean) {
        if (!tlsClass) return
        prefersTlsFlag.compareAndSet(failedSecure, !failedSecure)
    }

    fun resetForGeneration(generationId: Long) {
        generation.set(generationId)
        prefersTlsFlag.set(true)
    }
}

/**
 * A DNS-resolution failure cannot be repaired by switching between `https://`/`wss://` and
 * `http://`/`ws://`, so it must never flip the shared scheme preference (CT-I04-4.3c).
 * UnknownHostException is the dominant transient during a Wi-Fi <-> cellular switch, and
 * flipping on it silently downgraded every later request in that generation to cleartext.
 * Walks a bounded cause chain because OkHttp may wrap the original failure.
 */
internal fun Throwable?.isDnsResolutionFailure(): Boolean {
    var current: Throwable? = this
    var depth = 0
    while (current != null && depth < 4) {
        if (current is java.net.UnknownHostException) return true
        current = current.cause
        depth += 1
    }
    return false
}
