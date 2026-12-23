package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.AppContainer
import io.github.firstagentdev.byezapret.CascadeMarkersPort
import io.github.firstagentdev.byezapret.DispatchCommitState
import io.github.firstagentdev.byezapret.DispatchTicket
import io.github.firstagentdev.byezapret.DispatchTicketStore
import io.github.firstagentdev.byezapret.EngineClientPort
import io.github.firstagentdev.byezapret.EngineOrchestrator
import io.github.firstagentdev.byezapret.ExitWaitPort
import io.github.firstagentdev.byezapret.RuntimeArgsPort
import io.github.firstagentdev.byezapret.ValidationPort
import io.github.firstagentdev.byezapret.VpnCascadePort
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I05-2.4: pure container factory — process guard, lazy single instance, reset. */
class AppContainerTest {

    private class MemoryDispatchTicketStore : DispatchTicketStore {
        private var current: DispatchTicket? = null
        override fun read(): DispatchTicket? = current
        override fun write(ticket: DispatchTicket): Boolean {
            current = ticket
            return true
        }
        override fun commit(dispatchId: String, runId: Long): Boolean {
            val ticket = current ?: return false
            if (ticket.dispatchId != dispatchId || runId <= 0L) return false
            current = ticket.copy(commitState = DispatchCommitState.COMMITTED, committedRunId = runId)
            return true
        }
    }

    private class NoopPorts {
        val engine = object : EngineClientPort {
            override fun start(arguments: List<String>) = Unit
            override fun switchTo(arguments: List<String>, dispatchTicketJson: String) = Unit
            override fun stop() = Unit
            override fun queryStatus(queryId: Long) = Unit
        }
        val validation = object : ValidationPort {
            override fun validate(arguments: List<String>, onResult: (Boolean, String?) -> Unit) =
                onResult(true, null)
        }
        val exitWait = object : ExitWaitPort {
            override fun awaitExit(onExited: () -> Unit, onTimeout: () -> Unit) = onExited()
        }
        val args = object : RuntimeArgsPort {
            override fun persist(arguments: List<String>): Boolean = true
            override fun clear() = Unit
        }
        val markers = object : CascadeMarkersPort {
            override fun persistStopMarkers(): Boolean = true
            override fun markEnginePhase(): Boolean = true
            override fun clear() = Unit
            override fun isPending(): Boolean = false
            override fun isEnginePhase(): Boolean = false
        }
        val vpn = object : VpnCascadePort {
            override fun queryStatus() = Unit
            override fun stop() = Unit
        }
        fun build(): EngineOrchestrator =
            EngineOrchestrator(
                engineClient = engine,
                validation = validation,
                exitWait = exitWait,
                runtimeArgs = args,
                markers = markers,
                vpn = vpn,
                dispatchTicketStore = MemoryDispatchTicketStore(),
            )
    }

    @After
    fun tearDown() {
        AppContainer.reset()
    }

    @Test
    fun installRejectedOutsideMainProcessWithoutInvokingFactory() {
        var builds = 0
        val installed = AppContainer.install("io.github.firstagentdev.byezapret:engine", "io.github.firstagentdev.byezapret") {
            builds++
            NoopPorts().build()
        }
        assertFalse(installed)
        assertEquals("factory must never run outside the main process", 0, builds)
        assertNull(AppContainer.orchestrator)
    }

    @Test
    fun factoryInvokedLazilyOnFirstAccessOnly() {
        var builds = 0
        val installed = AppContainer.install("io.github.firstagentdev.byezapret", "io.github.firstagentdev.byezapret") {
            builds++
            NoopPorts().build()
        }
        assertTrue(installed)
        assertEquals("install must not build eagerly", 0, builds)

        val first = AppContainer.orchestrator
        assertNotNull(first)
        assertEquals(1, builds)

        val second = AppContainer.orchestrator
        assertEquals("second access must not rebuild", 1, builds)
        assertSame("single instance", first, second)
    }

    @Test
    fun resetClearsInstalledFactoryAndInstance() {
        AppContainer.install("io.github.firstagentdev.byezapret", "io.github.firstagentdev.byezapret") {
            NoopPorts().build()
        }
        assertNotNull(AppContainer.orchestrator)
        AppContainer.reset()
        assertNull(AppContainer.orchestrator)
    }
}
