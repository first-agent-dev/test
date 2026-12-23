package io.github.firstagentdev.byezapret

/** Identity of one HEV run: a new one for every tunnel start, never persisted. */
internal data class TunnelEpoch(
    val serviceInstanceId: String,
    val tunnelGeneration: Long,
)

/**
 * CT-I06-1.2: owner of the current [TunnelEpoch] and the in-memory gap epoch.
 *
 * Callback admission validates `(serviceInstanceId, tunnelGeneration, gapEpoch, runId)`
 * on the owner. Stop/revoke/failed start/recreate/PID restart invalidates the tunnel;
 * every callback stamped with an older tuple is stale and rejected.
 */
internal class HevTunnelSupervisor {
    @Volatile var currentEpoch: TunnelEpoch? = null
        private set

    /** In-memory begin/close race token only — never persisted, never a tunnel ID. */
    @Volatile var gapEpoch: Long = 0L
        private set

    /** Becomes current only for a matching native READY. */
    fun onNativeReady(serviceInstanceId: String, tunnelGeneration: Long): TunnelEpoch {
        val epoch = TunnelEpoch(serviceInstanceId, tunnelGeneration)
        currentEpoch = epoch
        return epoch
    }

    /** Opens an expected switch gap; pre-gap stamps become stale immediately. */
    fun onGapOpened(): Long {
        gapEpoch += 1L
        return gapEpoch
    }

    /** Closes the gap; the pre-close stamp stays stale (the epoch already moved). */
    fun onGapClosed() {
        gapEpoch += 1L
    }

    /** Stop/revoke/failed start/recreate/PID restart: no callback is admitted anymore. */
    fun invalidate() {
        currentEpoch = null
    }

    fun acceptCallback(
        epoch: TunnelEpoch?,
        gapEpoch: Long,
        runId: Long? = null,
        expectedRunId: Long? = null,
    ): Boolean {
        val current = currentEpoch ?: return false
        if (epoch == null || epoch != current) return false
        if (gapEpoch != this.gapEpoch) return false
        if (expectedRunId != null && runId != expectedRunId) return false
        return true
    }
}
