package io.github.firstagentdev.byezapret

/** Typed transport bits recorded from the default-network callback (BASIC_V1). */
enum class NetworkTransportKind { WIFI, CELLULAR, VPN }

/** Honest coverage of the callback-driven network session (ADR §8.5). */
enum class NetworkCoverage { PENDING, ACTIVE, LOST, UNKNOWN }

/** What the last callback did to the session (pure transition vocabulary). */
enum class NetworkTransition {
    AWAITING_INITIAL,
    CAPABILITIES_UPDATED,
    LINK_PROPERTIES_UPDATED,
    INITIAL_CALLBACKS_COMPLETE,
    BLOCKED_STATUS,
    IGNORED_STALE,
    SESSION_CHANGED,
    SESSION_LOST,
}

/**
 * Ordered callback snapshot (BASIC_V1): every field comes from the callback arguments,
 * never from synchronous getters; `schema` pins the vocabulary version.
 */
data class BasicNetworkContext(
    val schema: String,
    val networkKey: String,
    val capabilitiesObserved: Boolean,
    val linkObserved: Boolean,
    val isComplete: Boolean,
    val transports: Set<NetworkTransportKind>,
    val validated: Boolean,
    val metered: Boolean?,
    val captivePortal: Boolean,
    val hasPhysicalUnderlay: Boolean,
    val blocked: Boolean,
)

/** Result of one accepted/ignored callback; [context] is the session snapshot or null. */
data class NetworkSessionResult(
    val epoch: Long,
    val transition: NetworkTransition,
    val coverage: NetworkCoverage,
    val context: BasicNetworkContext?,
)

/**
 * CT-I06-1.1 / TEST-I06-1.1 (ADR §8.5, D-23): the shared BASIC_V1 network-session reducer.
 *
 * Telemetry-only: it never gates production Start/Next/VPN and never feeds the legacy
 * `PoolProfileKey` admission path. Fed by `registerDefaultNetworkCallback(callback,
 * mainHandler)` for the app's own UID (AOSP: a UID excluded from its own VPN follows the
 * physical default network). It stores the ordered callback arguments, exposes a
 * process-scoped [epoch] that moves ONLY on session boundaries (new/lost default network),
 * and reports PENDING/UNKNOWN until the initial `onAvailable → capabilities → link`
 * sequence completes. No TG debounce, no location identifiers, no synchronous getters.
 */
class NetworkSessionTracker {
    companion object {
        const val SCHEMA = "BASIC_V1"
        private const val MAX_CALLBACK_ORDER = 256
    }

    private var currentKey: String? = null
    private var capabilitiesObserved: Boolean = false
    private var linkObserved: Boolean = false
    private var transports: Set<NetworkTransportKind> = emptySet()
    private var validated: Boolean = false
    private var metered: Boolean? = null
    private var captivePortal: Boolean = false
    private var blocked: Boolean = false
    private val order = mutableListOf<String>()

    /** Process-scoped monotonic session epoch; 0 until the first callback. */
    var epoch: Long = 0L
        private set

    var coverage: NetworkCoverage = NetworkCoverage.PENDING
        private set

    var context: BasicNetworkContext? = null
        private set

    /** Ordered log of accepted callback names (bounded). */
    val callbackOrder: List<String>
        get() = order.toList()

    fun initialCallbacksComplete(): Boolean = context?.isComplete == true

    fun onAvailable(networkKey: String, elapsedMs: Long): NetworkSessionResult {
        if (currentKey == networkKey) return ignored(elapsedMs)
        val transition = if (currentKey == null) {
            // Fresh session: also covers the first network after a loss (epoch 0 → N+1).
            NetworkTransition.AWAITING_INITIAL
        } else {
            // A different default network while the old one is still active.
            NetworkTransition.SESSION_CHANGED
        }
        epoch += 1L
        currentKey = networkKey
        resetCapabilities()
        linkObserved = false
        blocked = false
        recordCallback("AVAILABLE")
        coverage = NetworkCoverage.PENDING
        publishContext()
        return result(transition)
    }

    fun onCapabilitiesChanged(
        networkKey: String,
        transports: Set<NetworkTransportKind>,
        validated: Boolean,
        captivePortal: Boolean,
        metered: Boolean?,
    ): NetworkSessionResult {
        if (currentKey == null || networkKey != currentKey) return ignored(0L)
        capabilitiesObserved = true
        this.transports = transports.toSet()
        this.validated = validated
        this.captivePortal = captivePortal
        this.metered = metered
        recordCallback("CAPABILITIES")
        publishContext()
        val transition = if (context?.isComplete == true) {
            NetworkTransition.INITIAL_CALLBACKS_COMPLETE
        } else {
            NetworkTransition.CAPABILITIES_UPDATED
        }
        return result(transition)
    }

    fun onLinkPropertiesChanged(networkKey: String, elapsedMs: Long): NetworkSessionResult {
        if (currentKey == null || networkKey != currentKey) return ignored(elapsedMs)
        linkObserved = true
        recordCallback("LINK")
        publishContext()
        val transition = if (context?.isComplete == true) {
            NetworkTransition.INITIAL_CALLBACKS_COMPLETE
        } else {
            NetworkTransition.LINK_PROPERTIES_UPDATED
        }
        return result(transition)
    }

    fun onBlockedStatusChanged(networkKey: String, blocked: Boolean): NetworkSessionResult {
        if (currentKey == null || networkKey != currentKey) return ignored(0L)
        this.blocked = blocked
        recordCallback("BLOCKED")
        publishContext()
        return result(NetworkTransition.BLOCKED_STATUS)
    }

    fun onLost(networkKey: String, elapsedMs: Long): NetworkSessionResult {
        if (currentKey == null || networkKey != currentKey) return ignored(elapsedMs)
        epoch += 1L
        currentKey = null
        resetCapabilities()
        linkObserved = false
        blocked = false
        recordCallback("LOST")
        coverage = NetworkCoverage.LOST
        context = null
        return NetworkSessionResult(
            epoch = epoch,
            transition = NetworkTransition.SESSION_LOST,
            coverage = coverage,
            context = null,
        )
    }

    private fun resetCapabilities() {
        capabilitiesObserved = false
        transports = emptySet()
        validated = false
        metered = null
        captivePortal = false
    }

    private fun hasPhysicalUnderlay(): Boolean =
        NetworkTransportKind.VPN !in transports &&
            (NetworkTransportKind.WIFI in transports || NetworkTransportKind.CELLULAR in transports)

    private fun publishContext() {
        val key = currentKey ?: return
        val complete = capabilitiesObserved && linkObserved
        val physical = capabilitiesObserved && hasPhysicalUnderlay()
        context = BasicNetworkContext(
            schema = SCHEMA,
            networkKey = key,
            capabilitiesObserved = capabilitiesObserved,
            linkObserved = linkObserved,
            isComplete = complete,
            transports = transports,
            validated = validated,
            metered = metered,
            captivePortal = captivePortal,
            hasPhysicalUnderlay = physical,
            blocked = blocked,
        )
        coverage = when {
            !complete -> NetworkCoverage.PENDING
            physical -> NetworkCoverage.ACTIVE
            else -> NetworkCoverage.UNKNOWN
        }
    }

    private fun recordCallback(name: String) {
        if (order.size >= MAX_CALLBACK_ORDER) order.removeAt(0)
        order += name
    }

    private fun ignored(elapsedMs: Long): NetworkSessionResult {
        require(elapsedMs >= 0L)
        return result(NetworkTransition.IGNORED_STALE)
    }

    private fun result(transition: NetworkTransition): NetworkSessionResult =
        NetworkSessionResult(epoch, transition, coverage, context)
}
