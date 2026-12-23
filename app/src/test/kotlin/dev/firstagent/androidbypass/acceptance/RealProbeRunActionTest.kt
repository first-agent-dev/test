package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.EngineListenerProbe
import io.github.firstagentdev.byezapret.EngineStateFacts
import io.github.firstagentdev.byezapret.ExpectedHttpOutcome
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.ObservedHttpOutcome
import io.github.firstagentdev.byezapret.ProbeBodyProfile
import io.github.firstagentdev.byezapret.ProbeCatalog
import io.github.firstagentdev.byezapret.ProbeFetcher
import io.github.firstagentdev.byezapret.ProbeNetwork
import io.github.firstagentdev.byezapret.ProbeTargetProfile
import io.github.firstagentdev.byezapret.RankingCommitResult
import io.github.firstagentdev.byezapret.RankingRunController
import io.github.firstagentdev.byezapret.RankingRunState
import io.github.firstagentdev.byezapret.RankingSnapshotStore
import io.github.firstagentdev.byezapret.RealProbeRun
import io.github.firstagentdev.byezapret.RealProbeRunAction
import io.github.firstagentdev.byezapret.RealRunMode
import io.github.firstagentdev.byezapret.RealRunSelection
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files

/**
 * TEST-WSR-L3-04 (WS-R L3-3; owner decisions 2026-12-22: neutral flag is switched
 * manually on the engine, the STRATEGY run defaults to the FIRST list entry):
 * the real-run action tags mode/network/strategy provenance (V-05), and a real
 * run NEVER commits the ranking snapshot — only the bounded run log lands
 * (INV5: measurement, not state; V-05: ranking display keeps synthetic claims).
 */
class RealProbeRunActionTest {

    private class FakeFetcher : ProbeFetcher {
        override fun fetch(url: String, viaEngine: Boolean): ObservedHttpOutcome =
            ObservedHttpOutcome(200, emptyList(), 1200, false)
    }

    private fun tempDir(): File = Files.createTempDirectory("wsr-real-action").toFile()

    private fun entry(id: String, line: String): StrategyPoolEntry =
        StrategyPoolEntry(id, "name-$id", line, "pool")

    private fun miniCatalog(): List<ProbeTargetProfile> = listOf(
        ProbeTargetProfile(
            probeId = "c1",
            groupId = ProbeCatalog.CONTROL_GROUP,
            host = "control.example",
            path = "/",
            bodyProfile = ProbeBodyProfile.COMPLETE_SMALL_BODY,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "c-200")),
            catalogRevision = "ws-r-probe-catalog-1",
        ),
        ProbeTargetProfile(
            probeId = "t1",
            groupId = ProbeCatalog.TARGET_GROUP,
            host = "target.example",
            path = "/",
            bodyProfile = ProbeBodyProfile.READ_TO_CAP,
            acceptedOutcomes = listOf(ExpectedHttpOutcome.FinalStatus(setOf(200), "t-200")),
            catalogRevision = "ws-r-probe-catalog-1",
        ),
    )

    @Test
    fun strategyRunDefaultsToFirstListEntryAndTagsProvenance() {
        val entries = listOf(entry("pool-01", "--split-pos 1"), entry("pool-02", "--split-pos 2"))
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.STRATEGY,
            network = ProbeNetwork.LTE,
            entries = entries,
            fetcher = FakeFetcher(),
            catalog = miniCatalog(),
        ).invoke()
        assertTrue(output.reportText.contains("# mode=STRATEGY"))
        assertTrue(output.reportText.contains("# network=LTE"))
        assertTrue(output.reportText.contains("# strategyId=pool-01"))
        assertTrue(output.reportText.contains("# strategyLine=--split-pos 1"))
        assertEquals(false, output.commitSnapshot)
    }

    @Test
    fun neutralFlagRunTagsTheNeutralStrategyLine() {
        val entries = listOf(entry("pool-01", "--split-pos 1"))
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.NEUTRAL_FLAG,
            network = ProbeNetwork.WIFI,
            entries = entries,
            fetcher = FakeFetcher(),
            catalog = miniCatalog(),
        ).invoke()
        assertTrue(output.reportText.contains("# mode=NEUTRAL_FLAG"))
        assertTrue(output.reportText.contains("# strategyId=${RealProbeRun.NEUTRAL_FLAG_STRATEGY_ID}"))
        assertTrue(output.reportText.contains("# strategyLine=${RealProbeRunAction.NEUTRAL_STRATEGY_LINE}"))
        assertTrue(output.reportText.contains("--- NO SCORING (calibration run) ---"))
    }

    @Test
    fun neutralStrategyLineIsTheAdmittedNoOpAndBlankStaysRejected() {
        // Operational contract (owner 2026-12-22): what to type for the no-strategy run.
        val accepted = ByedpiCliImporter.parse(RealProbeRunAction.NEUTRAL_STRATEGY_LINE)
        assertTrue("neutral line must import", accepted is ImportResult.Accepted)
        val ops = (accepted as ImportResult.Accepted).preset.groups.flatMap { it.operations }
        assertEquals(1, ops.size.toLong())
        assertEquals("udp-fake(0)", ops.single().summary())
        // The importer grammar refuses blank/junk lines — the neutral line is required.
        assertTrue(ByedpiCliImporter.parse("") is ImportResult.Rejected)
        assertTrue(ByedpiCliImporter.parse("нейтрально") is ImportResult.Rejected)
    }

    @Test
    fun realRunWritesTheRunLogButNeverCommitsTheRankingSnapshot() {
        val persistence = MemoryPayloadPersistence()
        persistence.payload = """{"epochMillis":1,"entries":[]}"""
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir)
        val states = ArrayList<RankingRunState>()
        val entries = listOf(entry("pool-01", "--split-pos 1"))
        val controller = RankingRunController(
            executor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
                Thread(r).apply { isDaemon = true }
            },
            callbackExecutor = java.util.concurrent.Executor { it.run() },
            store = store,
            runTask = RealProbeRunAction.runTaskFor(
                mode = RealRunMode.STRATEGY,
                network = ProbeNetwork.WIFI,
                entries = entries,
                fetcher = FakeFetcher(),
                catalog = miniCatalog(),
            ),
            clock = { 0L },
            onState = { states.add(it) },
        )
        controller.start()
        val deadline = System.currentTimeMillis() + 5000L
        while (states.none { it is RankingRunState.Done || it is RankingRunState.Failed } &&
            System.currentTimeMillis() < deadline
        ) {
            Thread.sleep(10L)
        }
        val done = states.last() as? RankingRunState.Done ?: error("terminal=$states")
        assertEquals(1L, done.entryCount.toLong()) // one scored target probe
        // The ranking snapshot payload was NOT rewritten by the real run (INV5/V-05).
        assertEquals("""{"epochMillis":1,"entries":[]}""", persistence.payload)
        // The run log landed in the bounded sequence.
        val logFile = File(dir, "ws-r-run-${done.logSeq}.log")
        assertTrue(logFile.isFile)
        assertTrue(logFile.readText(Charsets.UTF_8).contains("WS-R REAL PROBE RUN"))
    }

    @Test
    fun appendRunLogWritesBoundedLogWithoutTouchingThePayload() {
        val persistence = MemoryPayloadPersistence()
        val dir = tempDir()
        val store = RankingSnapshotStore(persistence, dir, maxRunLogs = 3)
        for (i in 1..4) {
            val result = store.appendRunLog("log-$i")
            assertTrue(result is RankingCommitResult.Committed)
        }
        assertEquals(null, persistence.payload)
        val names = (dir.list() ?: emptyArray()).filter { it.endsWith(".log") }.sorted()
        assertEquals(listOf("ws-r-run-2.log", "ws-r-run-3.log", "ws-r-run-4.log"), names)
    }

    @Test
    fun networkSelectionTogglesBetweenWifiAndLte() {
        val selection = RealRunSelection()
        assertEquals(ProbeNetwork.WIFI, selection.network)
        assertEquals(ProbeNetwork.LTE, selection.toggledNetwork().network)
        assertEquals(ProbeNetwork.WIFI, selection.toggledNetwork().toggledNetwork().network)
    }

    /**
     * TEST-WSR-L3-04: the action forwards the engine preflight — a dead listener
     * aborts a STRATEGY run before any attempt (calibration lesson 2026-12-22).
     */
    @Test
    fun deadEngineAbortsStrategyRunBeforeAnyAttempt() {
        val entries = listOf(entry("pool-01", "-o1+s -f-1"))
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.STRATEGY,
            network = ProbeNetwork.WIFI,
            entries = entries,
            fetcher = FakeFetcher(),
            engineProbe = { EngineListenerProbe.Result(false, "127.0.0.1:9 Connection refused (test)") },
        ).invoke()
        assertTrue(output.reportText.contains("--- ABORTED reason=ENGINE_LISTENER_UNREACHABLE"))
        assertTrue(output.reportText.contains("engineArm=DEAD"))
        assertFalse(output.commitSnapshot)
        assertEquals("ENGINE_LISTENER_UNREACHABLE", output.abortedReason)
        assertEquals("127.0.0.1:9 Connection refused (test)", output.abortedDetail)
    }

    /**
     * TEST-WSR-05 (WS-R-ADV-9): the preflight reports BOTH loopback endpoints
     * with each side's REAL outcome — the failure text is the runtime
     * exception's own message, so the log caption can never disagree with what
     * the socket actually dialled and experienced.
     */
    @Test
    fun engineListenerProbeReportsRealEndpointsAndRealFailureText() {
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val open = EngineListenerProbe.probe(port, 500)
        assertTrue(open.listenerOpen)
        assertTrue(open.detail, open.detail.contains("127.0.0.1:$port open"))
        assertTrue(open.detail, open.detail.contains("[::1]:$port"))
        server.close()

        val expectedFailure = runCatching {
            Socket().use { it.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 500) }
        }.exceptionOrNull()?.message
        val closed = EngineListenerProbe.probe(port, 500)
        assertFalse(closed.listenerOpen)
        assertTrue(closed.detail, expectedFailure != null && closed.detail.contains(expectedFailure))
    }

    /**
     * TEST-WSR-05 (WS-R-ADV-9): a listener that binds moments after the check
     * starts must NOT false-DEAD — the preflight retries a bounded number of
     * times before declaring the engine unreachable.
     */
    @Test
    fun engineListenerProbeRetrySeesAListenerThatBindsLate() {
        val port = ServerSocket(0).use { it.localPort }
        val binder = Thread {
            Thread.sleep(200)
            ServerSocket(port, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 4000
                runCatching { server.accept() }
            }
        }
        binder.isDaemon = true
        binder.start()
        val result = EngineListenerProbe.probeWithRetry(port, timeoutMs = 250, attempts = 4, gapMs = 300)
        assertTrue(result.listenerOpen)
        binder.join(4000)
    }

    /**
     * TEST-WSR-L3-04: the loopback listener probe reflects real TCP state —
     * reachable while bound, refused once closed.
     */
    @Test
    fun engineListenerProbeReflectsRealTcpState() {
        val loopback = InetAddress.getLoopbackAddress()
        val server = ServerSocket(0, 1, loopback)
        val port = server.localPort
        assertTrue(EngineListenerProbe.reachable(loopback, port, 500))
        // The DEFAULT host must be the IPv4 literal the engine binds (WS-R-ADV-8):
        // a default-host probe reaches a 127.0.0.1-bound listener even where
        // InetAddress.getLoopbackAddress() would pick ::1.
        assertTrue(EngineListenerProbe.reachable(port = port, timeoutMs = 500))
        server.close()
        assertFalse(EngineListenerProbe.reachable(port = port, timeoutMs = 500))
    }

    /**
     * TEST-WSR-L3-04 run-budget bound (WS-R-ADV-1): the action wraps every fetch
     * in a hard wall-clock deadline — a hung attempt (DNS/connect-stack blackhole,
     * observed 65-123 s on device) becomes a transport failure instead of
     * burning the FGS budget.
     */
    @Test
    fun hungAttemptIsCutByTheWallClockDeadline() {
        val hung = ProbeFetcher { _, _ ->
            Thread.sleep(60_000)
            ObservedHttpOutcome(200, emptyList(), 0, false)
        }
        val started = System.nanoTime()
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.NEUTRAL_FLAG,
            network = ProbeNetwork.WIFI,
            entries = emptyList(),
            fetcher = hung,
            rounds = 1,
            attemptDeadlineMs = 150,
        ).invoke()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("run must finish fast, took ${elapsedMs}ms", elapsedMs < 10_000)
        assertTrue(output.reportText.contains("status=-1"))
        assertTrue(output.reportText.contains("class=TransportFailure"))
    }

    @Test
    fun fastAttemptPassesThroughTheDeadlineWrapper() {
        val fast = ProbeFetcher { _, _ -> ObservedHttpOutcome(204, emptyList(), 0, false) }
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.NEUTRAL_FLAG,
            network = ProbeNetwork.WIFI,
            entries = emptyList(),
            fetcher = fast,
            rounds = 1,
        ).invoke()
        assertTrue(output.reportText.contains("status=204"))
    }

    /**
     * TEST-WSR-L3-04 (WS-R-ADV-2/3, owner correction 2026-12-22): the run log
     * carries the engine state really loaded at task start and the measured
     * transport — supplied display-only by the wiring.
     */
    @Test
    fun runLogCarriesEngineStateFactsAndMeasuredTransport() {
        val output = RealProbeRunAction.runTaskFor(
            mode = RealRunMode.STRATEGY,
            network = ProbeNetwork.LTE,
            entries = listOf(entry("pool-01", "--split-pos 1")),
            fetcher = FakeFetcher(),
            rounds = 1,
            engineState = {
                EngineStateFacts(
                    line = "-f-1 -Qr -r1+s -d8+s",
                    argv = "-f-1 -Qr -r1+s -d8+s --ip 127.0.0.1 --port 1080",
                )
            },
            transportProbe = { "CELLULAR" },
        ).invoke()
        assertTrue(output.reportText.contains("# engineStrategy=-f-1 -Qr -r1+s -d8+s"))
        assertTrue(output.reportText.contains("# engineArgv=-f-1 -Qr -r1+s -d8+s --ip 127.0.0.1 --port 1080"))
        assertTrue(output.reportText.contains("# transport=CELLULAR (measured at run start)"))
        assertTrue(output.reportText.contains("# network=LTE"))
        assertFalse(output.commitSnapshot)
    }
}
