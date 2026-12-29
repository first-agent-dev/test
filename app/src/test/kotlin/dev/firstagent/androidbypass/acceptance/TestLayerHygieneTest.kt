package dev.firstagent.androidbypass.acceptance

import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * TEST-I06-5.2 (CT-I06-5.2): the androidTest tree carries ONLY the
 * system-boundary smokes listed here and no one-shot sampler/witness machinery. Resolution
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
        // CT-I07-2.1: only Android's linker can show that a library copy really unloads.
        "EnginePortsAcceptanceTest#sixCopiesRunTogetherAndFiftySwapsLeakNothing",
        // CT-I07-3.2: a process of its own, real copies in it, and an end that leaves nothing behind.
        "LabAcceptanceTest#theCheckRunsInItsOwnProcessAndLeavesWithIt",
        "TgRelayServiceInstrumentationTest#startsBindsLoopbackAndRestartsCleanlyOnSamePortWithoutFgsCrash",
        // CT-I04-9.1 (H-03): the second start adopts its generation while the first binds.
        "TgRelayServiceInstrumentationTest#secondStartAdoptsGenerationWhileFirstIsStartingAndOtherPortFailsHonestly",
        "TgRelayServiceInstrumentationTest#stopImmediatelyAfterStartReleasesThePortAndSuppressesLateReady",
        // SLICE-I07-23 (A24/A26): real collision rotation and held-socket scheduler witnesses.
        "TgCollisionRotationInstrumentationTest#badInitStormRotatesPortPersistsAndConnectActionOpensMainActivity",
        "TgSessionHoldAcceptanceTest#heldSocketSurvivesUntilSchedulerClosesIt",
    )

    private fun androidTestRoot(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        while (dir != null) {
            val candidate = File(dir, "app/src/androidTest")
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        fail(
            "app/src/androidTest not found walking up from ${File(System.getProperty("user.dir") ?: ".").absolutePath}; " +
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
        var annotationCount = 0
        for (file in sources) {
            val text = file.readText()
            if (forbidden.containsMatchIn(text)) {
                violations += "one-shot sampler/witness machinery in ${file.name}"
            }
            annotationCount += Regex("""@Test\b""").findAll(text).count()
            val className = Regex("""(?:class|object)\s+(\w+)""").find(text)?.groupValues?.get(1) ?: continue
            // Broad enough for `@Test`, `@Test(args)`, `public void` and `private fun` shapes;
            // anything the count guard below sees but this regex misses is a hidden test.
            Regex("""@Test(?:\([^)]*\))?\s+(?:public\s+|private\s+|internal\s+)?(?:fun|void)\s+(\w+)\s*\(""").findAll(text).forEach { match ->
                discovered += "$className#${match.groupValues[1]}"
            }
        }
        assertTrue("sampler/witness machinery must stay deleted: $violations", violations.isEmpty())
        assertTrue(
            "every @Test annotation must name one of the allowlisted methods; " +
                "annotations=$annotationCount discovered=${discovered.size} - a hidden shape escapes discovery",
            annotationCount == discovered.size,
        )
        assertTrue(
            "androidTest must contain exactly the allowlisted system-boundary smokes; " +
                "extra=${discovered - allowlist} missing=${allowlist - discovered}",
            discovered == allowlist,
        )
    }
}
