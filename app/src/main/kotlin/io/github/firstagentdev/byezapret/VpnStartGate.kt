package io.github.firstagentdev.byezapret

/**
 * D-88: the VPN carries traffic to ByeDPI, so it starts only over a proxy that is up or starting.
 * A refused tap puts «start the proxy first» on the VPN status line; [hintOutdated] says when that
 * line stopped being true, because the VPN phase itself does not change at that moment.
 */
internal class VpnStartGate {
    private var hintShown = false

    /** False: the tap is refused and the caller shows the hint. */
    fun admit(proxy: ProxyUiPhase?): Boolean {
        hintShown = !carriesVpn(proxy)
        return !hintShown
    }

    /** True once, when the proxy is up again while the hint is still on the screen. */
    fun hintOutdated(proxy: ProxyUiPhase): Boolean {
        if (!hintShown || !carriesVpn(proxy)) return false
        hintShown = false
        return true
    }

    private fun carriesVpn(proxy: ProxyUiPhase?) = when (proxy) {
        ProxyUiPhase.RUNNING, ProxyUiPhase.VALIDATING, ProxyUiPhase.STARTING -> true
        else -> false
    }
}
