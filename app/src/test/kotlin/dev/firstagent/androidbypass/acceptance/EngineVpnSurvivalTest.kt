package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.VpnUpstreamHealthAction
import io.github.firstagentdev.byezapret.VpnUpstreamHealthTracker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineVpnSurvivalTest {
    private fun appFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromAppModule = File("..", relativePath)
        if (fromAppModule.exists()) return fromAppModule
        error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    @Test
    fun manifestKeepsEngineAliveOnTaskRemoval() {
        val manifest = appFile("app/src/main/AndroidManifest.xml").readText()
        val engineBlock = Regex("""<service[^>]*android:name="\.ByedpiEngineService"[\s\S]*?</service>""")
            .find(manifest)?.value
            ?: error("ByedpiEngineService declaration not found in AndroidManifest.xml")

        assertTrue(
            "ByedpiEngineService must declare android:stopWithTask=\"false\"",
            engineBlock.contains("""android:stopWithTask="false""""),
        )
        assertFalse(
            "ByedpiEngineService must not declare android:stopWithTask=\"true\"",
            engineBlock.contains("""android:stopWithTask="true""""),
        )
    }

    @Test
    fun engineServiceOnTaskRemovedDoesNotStopActiveEngine() {
        val source = appFile("app/src/main/kotlin/io/github/firstagentdev/byezapret/ByedpiEngineService.kt").readText()
        val onTaskRemovedBlock = Regex("""override fun onTaskRemoved\([^)]*\)\s*\{[\s\S]*?super\.onTaskRemoved\(rootIntent\)\s*\}""")
            .find(source)?.value
            ?: error("onTaskRemoved() not found in ByedpiEngineService.kt")

        assertFalse(
            "onTaskRemoved() must not stop the active engine when swiped from Recents",
            onTaskRemovedBlock.contains("requestNativeStop("),
        )
    }

    @Test
    fun upstreamHealthTrackerTriggersLossAfterConsecutiveFailures() {
        val tracker = VpnUpstreamHealthTracker(maxConsecutiveFailures = 2)

        assertEquals(VpnUpstreamHealthAction.HEALTHY, tracker.recordProbe(reachable = true))
        assertEquals(VpnUpstreamHealthAction.TRANSIENT_FAILURE, tracker.recordProbe(reachable = false))
        assertEquals(VpnUpstreamHealthAction.UPSTREAM_LOST, tracker.recordProbe(reachable = false))
    }

    @Test
    fun upstreamHealthTrackerResetsCounterAfterRecovery() {
        val tracker = VpnUpstreamHealthTracker(maxConsecutiveFailures = 2)

        assertEquals(VpnUpstreamHealthAction.TRANSIENT_FAILURE, tracker.recordProbe(reachable = false))
        assertEquals(VpnUpstreamHealthAction.HEALTHY, tracker.recordProbe(reachable = true))
        assertEquals(VpnUpstreamHealthAction.TRANSIENT_FAILURE, tracker.recordProbe(reachable = false))
    }
}
