package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ProxyUiPhase
import io.github.firstagentdev.byezapret.VpnStartGate
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-88: the VPN starts only over a proxy that is up or starting, and the hint must not outlive its reason. */
class VpnStartGateTest {

    @Test
    fun `VPN starts over a running or a starting proxy only`() {
        val admitted = ProxyUiPhase.entries.filter { VpnStartGate().admit(it) }
        assertEquals(listOf(ProxyUiPhase.VALIDATING, ProxyUiPhase.STARTING, ProxyUiPhase.RUNNING), admitted)
        assertEquals(false, VpnStartGate().admit(null))
    }

    @Test
    fun `the hint goes away once, when the proxy starts`() {
        val gate = VpnStartGate()
        gate.admit(ProxyUiPhase.STOPPED)
        val phases = listOf(ProxyUiPhase.STOPPING, ProxyUiPhase.STOPPED, ProxyUiPhase.STARTING, ProxyUiPhase.RUNNING)
        assertEquals(listOf(false, false, true, false), phases.map(gate::hintOutdated))
    }

    @Test
    fun `without a refused tap the VPN status stays as it is`() {
        val gate = VpnStartGate()
        assertEquals(false, gate.hintOutdated(ProxyUiPhase.RUNNING))
        gate.admit(ProxyUiPhase.STOPPED)
        gate.admit(ProxyUiPhase.RUNNING)
        assertEquals(false, gate.hintOutdated(ProxyUiPhase.RUNNING))
    }
}
