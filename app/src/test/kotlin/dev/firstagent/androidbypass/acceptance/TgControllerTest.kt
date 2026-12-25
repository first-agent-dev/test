package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgController
import io.github.firstagentdev.byezapret.TgUiPhase
import io.github.firstagentdev.byezapret.TgUiState
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TgControllerTest {
    private fun appFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromAppModule = File("..", relativePath)
        if (fromAppModule.exists()) return fromAppModule
        error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun replaysLiveStateOnReattachAndRejectsStaleCallbacks() {
        val controller = TgController()
        val gen1 = controller.beginStart(1443)
        val gen2 = controller.beginStart(1443)

        assertFalse("Stale generation $gen1 must be rejected", controller.onServiceState(TgUiPhase.RUNNING, 1443, callbackGeneration = gen1))
        assertEquals(TgUiPhase.STARTING, controller.state.phase)

        assertTrue(controller.onServiceState(TgUiPhase.RUNNING, 1443, callbackGeneration = gen2))
        assertEquals(TgUiPhase.RUNNING, controller.state.phase)

        val replayed = mutableListOf<TgUiState>()
        controller.attachListener { replayed += it }
        assertEquals(1, replayed.size)
        assertEquals(TgUiPhase.RUNNING, replayed.last().phase)
    }

    @Test
    fun startingOrRunningNeverOverwritesActiveStopping() {
        val controller = TgController()
        controller.onServiceState(TgUiPhase.RUNNING, 1443)
        controller.beginStop()

        assertFalse(controller.onServiceState(TgUiPhase.RUNNING, 1443))
        assertFalse(controller.onServiceState(TgUiPhase.STARTING, 1443))
        assertEquals(TgUiPhase.STOPPING, controller.state.phase)

        assertTrue(controller.onServiceState(TgUiPhase.STOPPED, 1443))
        assertEquals(TgUiPhase.STOPPED, controller.state.phase)
    }

    @Test
    fun manifestDeclaresTgRelayServiceAndTgSchemeQueries() {
        val manifest = appFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(
            "AndroidManifest must declare tg:// VIEW intent in <queries>",
            manifest.contains("""android:scheme="tg""""),
        )
        val tgServiceBlock = Regex("""<service[^>]*android:name="\.TgRelayService"[\s\S]*?</service>""")
            .find(manifest)?.value
            ?: error("TgRelayService declaration not found in AndroidManifest.xml")

        assertTrue(tgServiceBlock.contains("""android:stopWithTask="false""""))
        assertTrue(tgServiceBlock.contains("""android:foregroundServiceType="specialUse""""))
        assertTrue(tgServiceBlock.contains("""android:exported="false""""))
    }

    @Test
    fun vpnModeServiceExcludesBothPlayAndDirectTelegramPackages() {
        val vpnSource = appFile("app/src/main/kotlin/io/github/firstagentdev/byezapret/VpnModeService.kt").readText()
        assertTrue(vpnSource.contains("org.telegram.messenger"))
        assertTrue(vpnSource.contains("org.telegram.messenger.web"))
    }

    @Test
    fun syncWithServiceActiveReconcilesDeadBackgroundServiceAndRejectsStaleFailure() {
        val tg = TgController()
        val gen1 = tg.beginStart(1443)
        assertTrue(tg.onServiceState(TgUiPhase.RUNNING, 1443, callbackGeneration = gen1))

        val gen2 = tg.beginStart(1444)
        // Stale FAILED from gen1 must be rejected
        assertFalse(tg.onServiceState(TgUiPhase.FAILED, 1443, error = "old", callbackGeneration = gen1))
        assertEquals(TgUiPhase.STARTING, tg.state.phase)

        assertTrue(tg.onServiceState(TgUiPhase.RUNNING, 1444, callbackGeneration = gen2))
        // If service died in background, syncWithServiceActive(false) must reconcile to STOPPED
        tg.syncWithServiceActive(isServiceActive = false, port = 1444)
        assertEquals(TgUiPhase.STOPPED, tg.state.phase)
    }
    /**
     * CT-I04-8.1 (INV6, adversarial CZ-04): Stop then Start in quick succession — READY carrying
     * the new start's generation must replace STOPPING, not be dropped by the STOPPING guard.
     * Before the fix the UI stayed "Останавливается…" forever while the relay was running.
     */
    @Test
    fun readyOfTheNewStartIsAcceptedFromStopping() {
        val controller = TgController()
        val startGen = controller.beginStart()
        assertTrue(controller.onServiceState(TgUiPhase.RUNNING, 1443, callbackGeneration = startGen))
        controller.beginStop()
        assertEquals(TgUiPhase.STOPPING, controller.state.phase)
        val restartGen = controller.beginStart()
        assertTrue(
            "READY of the restart start must be accepted from STOPPING",
            controller.onServiceState(TgUiPhase.RUNNING, 1443, callbackGeneration = restartGen),
        )
        assertEquals(TgUiPhase.RUNNING, controller.state.phase)
    }

    /**
     * CT-I04-8.1 (INV6, adversarial CZ-04): resume-sync unsticks STOPPING only when a restart was
     * requested after the stop; a plain stop stays STOPPING until the STOPPED callback arrives.
     */
    @Test
    fun syncUnsticksStoppingOnlyWhenRestartWasRequested() {
        val plain = TgController()
        plain.beginStart()
        plain.onServiceState(TgUiPhase.RUNNING, 1443)
        plain.beginStop()
        plain.syncWithServiceActive(true)
        assertEquals(TgUiPhase.STOPPING, plain.state.phase)

        val restarted = TgController()
        restarted.beginStart()
        restarted.onServiceState(TgUiPhase.RUNNING, 1443)
        restarted.beginStop()
        restarted.beginStart()
        restarted.syncWithServiceActive(true)
        assertEquals(TgUiPhase.RUNNING, restarted.state.phase)
    }

}
