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

    companion object {
        const val DEFAULT_COOLDOWN_MS: Long = 30_000L
    }
}
