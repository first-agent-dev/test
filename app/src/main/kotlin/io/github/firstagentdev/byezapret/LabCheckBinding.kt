package io.github.firstagentdev.byezapret

/**
 * CT-I07-16.3 (INV11.24, adversarial CZ-01): pairing for the `:lab` check connection held by
 * `ByedpiEngineService`. `bindService` returning false registers nothing, so the matching
 * `unbindService` must never be issued for it — an unregistered unbind throws
 * `IllegalArgumentException` and takes the `:engine` process down with it. One claim at a time;
 * a successful bind ends with exactly one unbind.
 */
internal class LabCheckBinding {
    private var checking = false
    private var registered = false

    /** Claims the check; false when one is already claimed. */
    fun claim(): Boolean {
        if (checking) return false
        checking = true
        return true
    }

    /** Records whether the bind registered the connection; a failed bind releases the claim at once. */
    fun bound(bindAccepted: Boolean) {
        registered = bindAccepted
        if (!bindAccepted) checking = false
    }

    /** Ends the claim; true means the caller must unbind (only after a successful bind). */
    fun end(): Boolean {
        if (!checking) return false
        checking = false
        val was = registered
        registered = false
        return was
    }
}
