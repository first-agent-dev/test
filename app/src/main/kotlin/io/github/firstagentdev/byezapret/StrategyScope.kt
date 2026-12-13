package io.github.firstagentdev.byezapret

import java.security.MessageDigest

/**
 * CT-I05-5.2 (slot B): the strategy-owned `-H` scope.
 *
 * A strategy line that carries an inline hostlist owns its domain scope:
 * materialization uses it instead of the session selection for that strategy,
 * and its own deterministic domain hash replaces `activeDomainSetHash` for
 * pool profile keys, feedback context and the ladder conflict re-check while
 * that strategy is active. Strategy domains never enter [DomainSetStore];
 * session domains never enter the strategy set.
 */
internal object StrategyScope {
    /** The strategy-owned hostlist of [line], or null when the line carries no `-H`. */
    fun hostlistOf(line: String): ByedpiHostlist? = when (val result = ByedpiCliImporter.parse(line)) {
        is ImportResult.Rejected -> null
        is ImportResult.Accepted -> result.preset.strategyHostlist
    }

    /** Deterministic domain-scope hash: lowercase SHA-256 hex of the canonical newline join. */
    fun hashOf(domains: List<String>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(domains.joinToString("\n").toByteArray(Charsets.UTF_8))
            .joinToString(separator = "") { byte -> "%02x".format(byte) }

    /** Effective scope: the strategy scope when [line] owns one, otherwise the session scope. */
    fun effective(session: RuntimeScope, line: String): RuntimeScope {
        val hostlist = hostlistOf(line) ?: return session
        val merged = (ByedpiHostlist.parse((session.hostlist.domains + hostlist.domains).joinToString("\n")) as HostlistResult.Accepted).hostlist
        return RuntimeScope(
            hostlist = merged,
            activeDomainSetHash = hashOf(merged.domains),
            effectiveDomains = merged.domains,
            excludesApplied = emptyList(),
        )
    }

    /** Effective scope hash for pool profile keys and feedback context. */
    fun effectiveHash(sessionHash: String, line: String): String =
        hostlistOf(line)?.let { hostlist -> hashOf(hostlist.domains) } ?: sessionHash
}
