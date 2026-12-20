package dev.firstagent.androidbypass.acceptance

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * TEST-I06-5.2 (CT-I06-5.2): the androidTest tree carries ONLY the eight
 * system-boundary smokes and no one-shot sampler/witness machinery. Resolution
 * walks UP from the working directory (module-dir, repo-root and IDE runners all
 * work) and fails LOUDLY when `app/src/androidTest` cannot be located — a silent
 * pass would hide a tree move and gut the contract.
 */
class TestLayerHygieneTest {

    private val allowlist = setOf(
        "DpiNativeLifecycleAcceptanceTest#validateInFreshProcessWithoutBindingListener",
        "DpiNativeLifecycleAcceptanceTest#engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
        "DpiNativeLifecycleAcceptanceTest#occupiedPortAndStartupCancellationDoNotReportRunning",
        "DpiVpnAcceptanceTest#preflightTestPackageUidReachesFixtureWithoutVpn",
        "DpiVpnAcceptanceTest#hevNativeBridgeLoadsPinnedRevisionAndExposesStats",
        "DpiVpnAcceptanceTest#startHevVpnWithRoutedProbeStopCascadeAndSystemRevoke",
        "DpiProxyAcceptanceTest#startProxyAndCompleteRealSocksRequest",
        "TgRelayServiceInstrumentationTest#startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash",
    )

    private fun androidTestRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/androidTest")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        fail(
            "app/src/androidTest not found walking up from ${File(System.getProperty("user.dir")).absolutePath}; " +
                "the hygiene contract must fail loudly, never silently pass",
        )
        throw AssertionError("unreachable")
    }

    @Test
    fun androidTestCarriesOnlySystemBoundarySmokesWithNoOneShotSamplers() {
        val root = androidTestRoot()
        val sources = root.walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .toList()
        assertTrue("app/src/androidTest must contain sources", sources.isNotEmpty())

        val forbidden = Regex("captureProjectionWitness|screenWatcher|ProjectionWitness|Sampler")
        val violations = mutableListOf<String>()
        val discovered = mutableSetOf<String>()
        for (file in sources) {
            val text = file.readText()
            if (forbidden.containsMatchIn(text)) {
                violations += "one-shot sampler/witness machinery in ${file.name}"
            }
            val className = Regex("""(?:class|object)\s+(\w+)""").find(text)?.groupValues?.get(1) ?: continue
            Regex("""@Test\s+(?:fun|void)\s+(\w+)\s*\(""").findAll(text).forEach { match ->
                discovered += "$className#${match.groupValues[1]}"
            }
        }
        assertTrue("sampler/witness machinery must stay deleted: $violations", violations.isEmpty())
        assertTrue(
            "androidTest must contain exactly the eight system-boundary smokes; " +
                "extra=${discovered - allowlist} missing=${allowlist - discovered}",
            discovered == allowlist,
        )
    }
}
