package io.github.firstagentdev.byezapret

/**
 * Storm instrumentation (owner's test 2026-12-27): 57 642 sockets were refused in eight minutes, every
 * one of them an obf2-shaped handshake whose key we do not hold, and nothing in the journal or on the
 * phone said **who** was knocking. The owner checked Telegram for a stale proxy entry and there is
 * none - so the storm has to be named by the platform, not guessed at.
 *
 * Android can answer that: `ConnectivityManager.getConnectionOwnerUid` maps a loopback 4-tuple to the
 * UID that owns the connection, and `PackageManager.getPackagesForUid` turns the UID into a name. One
 * line per half a minute during a storm is enough to tell "another app on this phone" from "our own
 * process" from "the platform would not say".
 *
 * Shape-only (INV3): a UID, a package name and a port number - never payload, never a secret.
 */
internal object TgPeerOwner {
    /** The platform refused to name the owner (or the call is not available on this build). */
    const val UNKNOWN = "unknown"

    /**
     * The socket belongs to this very app. Worth its own label: an app storming its own port is a bug
     * of ours (a retry loop with a stale secret), not a user mistake, and the two need different fixes.
     */
    const val SELF = "self"

    /**
     * Names the owner from an already-resolved UID. Pure on purpose: the platform call is untestable on
     * the JVM, the decision it feeds is not.
     */
    fun label(uid: Int, packages: List<String>, selfUid: Int): String = when {
        uid < 0 -> UNKNOWN
        uid == selfUid -> if (packages.isEmpty()) SELF else "$SELF:${packages.first()}"
        packages.isEmpty() -> "uid:$uid"
        else -> packages.take(2).joinToString(",")
    }
}
