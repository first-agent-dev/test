package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.CheckService
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.CheckResult
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.CheckStatus
import io.github.firstagentdev.byezapret.ClientHello
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.EngineCopy
import io.github.firstagentdev.byezapret.EnginePorts
import io.github.firstagentdev.byezapret.Lab
import io.github.firstagentdev.byezapret.LabEngine
import io.github.firstagentdev.byezapret.LabHello
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Probe
import io.github.firstagentdev.byezapret.StrategyChecks
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.TcpSocketState
import io.github.firstagentdev.byezapret.Verdict
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.LinkedBlockingQueue
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-3.7 (INV11): the lab uses the relay and the engine copies of live traffic, with real sockets. */
class LabEngineTest {
    private val engines = CopyOnWriteArrayList<FakeEngine>()
    private val lines = CopyOnWriteArrayList<List<String>>()
    private val records = CopyOnWriteArrayList<ConnectionRecord>()

    /** Lines with `bad` do not reach the server, lines with `broken` do not start. */
    private inner class Copy : EngineCopy {
        private var engine: FakeEngine? = null
        override fun start(arguments: List<String>, waitMs: Long, onExit: () -> Unit): Boolean {
            if ("--broken" in arguments) return false
            lines += arguments.drop(2)
            engine = FakeEngine(arguments[1].toInt()).also {
                if (arguments.any { argument -> argument == "7" }) it.silent += SERVER
                it.refuse += DEAD
                engines += it
            }
            return true
        }
        override fun requestStop() { engine?.close() }
        override fun stop(waitMs: Long): Boolean = true.also { requestStop() }
    }

    private fun lab(
        sockets: List<TcpSocketState> = emptyList(),
        pending: LinkedBlockingQueue<ConnectionRecord> = LinkedBlockingQueue(),
    ) = LabEngine(
        copies = List(EnginePorts.COPIES) { Copy() },
        tcpState = { _, _ -> sockets },
        network = { "cellular" },
        log = records::add,
        records = pending,
        resolve = { host -> if (host == "gone.example") emptyList() else listOf(InetAddress.getByName(if (host == "dead.example") DEAD else SERVER)) },
    )

    @Test
    fun sendsItsOwnClientHelloThroughTheStrategyAndReportsTheOutcomeOfTheRelay() = lab().use { lab ->
        val good = checkNotNull(lab.attempt("s1", listOf("--split", "1"), "youtube", VIDEO))
        assertEquals(Outcome.OK, good.outcome)
        assertEquals("s1", good.strategy)
        assertEquals("the strategy, and nothing without bypass", listOf(listOf("--split", "1")), lines.toList())
        val sent = checkNotNull(engines.single().firstReads.poll()).second
        assertEquals("the server name is ours", VIDEO, ClientHello.serverName(sent))
        assertTrue("one whole message", ClientHello.isWhole(sent) && sent.size == records.single().helloBytes)
        assertEquals("the journal tells our checks from the apps", "lab", records.single().json().getString("origin"))
        assertEquals("youtube", records.single().service)

        assertEquals("a dead server is not the fault of the strategy", Outcome.ENGINE_REFUSED, lab.attempt("s1", listOf("--split", "1"), "youtube", "dead.example")?.outcome)
        assertEquals(Outcome.DNS, lab.attempt("s1", listOf("--split", "1"), "youtube", "gone.example")?.outcome)
        assertEquals("a copy that does not start is no verdict", null, lab.attempt("s2", listOf("--broken"), "youtube", VIDEO))
        assertEquals("the lab goes on after it", Outcome.OK, lab.attempt("s3", listOf("--split", "3"), "youtube", VIDEO)?.outcome)
    }

    @Test
    fun silenceIsAFailureNamedByTheKernelAsForLiveTraffic() {
        val lost = TcpSocketState(state = 1, acked = 1, received = 0, unacked = 2, retransmits = 5)
        lab(listOf(lost)).use { lab ->
            assertEquals(Outcome.HELLO_LOST, lab.attempt("s7", listOf("--split", "7"), "youtube", VIDEO)?.outcome)
        }
    }

    @Test
    fun ownClientHelloHasTheShapeOfLiveOnes() {
        // Live ones on the phone: 1541…1569 bytes, two TCP segments.
        for (name in listOf(VIDEO, "youtubei.googleapis.com", "www.instagram.com")) {
            val hello = LabHello.of(name, Random(7))
            assertEquals(name, ClientHello.serverName(hello))
            assertTrue("${hello.size}", ClientHello.isWhole(hello) && hello.size in 1500..1600)
        }
        val places = (1..20).map { String(LabHello.of(VIDEO), Charsets.ISO_8859_1).indexOf(VIDEO) }.toSet()
        assertTrue("the name stands in different places, as Chrome does it", places.size > 5)
        assertNotEquals(LabHello.of(VIDEO).toList(), LabHello.of(VIDEO).toList())

        // Servers check the post-quantum key: 768 numbers of 12 bits, all below 3329.
        val hello = LabHello.of(VIDEO, Random(3))
        val text = String(hello, Charsets.ISO_8859_1)
        val key = text.indexOf("\u0011\u00ec\u0004\u00c0") + 4
        for (at in key until key + 1152 step 3) {
            val (a, b, c) = (0..2).map { hello[at + it].toInt() and 0xff }
            assertTrue(a or (b and 0xf shl 8) < 3329 && (b shr 4 or (c shl 4)) < 3329)
        }
    }

    @Test
    fun aWholeCheckLeavesItsResultsAndSkipsTheLineThatKilledTheLastOne() {
        val file = File(Files.createTempDirectory("lab").toFile(), StrategyChecks.FILE)
        val checks = StrategyChecks(file, "17.3")
        val strategies = listOf("-s1", "-s7", "-s2", "no such option").mapIndexed { at, line -> StrategyPoolEntry("p$at", "P$at", line, "test") }
        val services = listOf(CheckService("youtube", listOf(listOf(VIDEO))))
        fun run(control: () -> Probe = { Probe.ONLINE }) = lab().use { engine ->
            Lab(strategies, services, engine, checks, "cellular", { "cellular/1" }, control).run()
        }
        assertEquals(CheckState.DONE, run())
        val report = checks.read()
        assertEquals(listOf(Verdict.WORKS, Verdict.FAILS, Verdict.WORKS), report.checks.map { it.verdict })
        assertEquals(listOf("p0", "p1", "p2"), report.checks.map { it.strategyId })
        assertEquals(CheckState.DONE, report.status?.state)
        assertEquals("nothing is being tried now", null, report.status?.trying)
        assertEquals("the next check by itself waits", true, report.starts.getValue("cellular").useful)

        // The process died while p0 was being tried: the file still says so.
        checks.write(checkNotNull(report.status).copy(state = CheckState.RUNNING, trying = "p0"))
        records.clear()
        run()
        assertTrue("p0 is left out this time", records.none { it.attempts.last().strategy == "p0" })
        assertEquals(listOf("p0"), checks.read().status?.skipped)

        // And the run without p0 died as well, at p1: the next one leaves both out.
        checks.write(checkNotNull(checks.read().status).copy(state = CheckState.RUNNING, trying = "p1"))
        records.clear()
        run()
        assertEquals(setOf("p2"), records.map { it.attempts.last().strategy }.toSet())
        run()
        assertTrue("and only this time", records.any { it.attempts.last().strategy == "p0" })

        // CT-I07-20.2 (A1-1): control always INCONCLUSIVE and nothing measured yet in THIS run
        // — the run stops as INCONCLUSIVE; previously stored checks are not erased.
        assertEquals(CheckState.INCONCLUSIVE, run { Probe.INCONCLUSIVE })
        assertEquals("a check without a proven network does not erase what is known", 3, checks.read().checks.size)
    }

    @Test
    fun theStopButtonIsWrittenDownAndNothingFollowsIt() {
        val file = File(Files.createTempDirectory("lab").toFile(), StrategyChecks.FILE)
        val checks = StrategyChecks(file, "17.3")
        lab().use { engine ->
            lateinit var lab: Lab
            val seen = ArrayList<String?>()
            lab = Lab(
                strategies = (1..5).map { StrategyPoolEntry("p$it", "P$it", "-s$it", "test") },
                services = listOf(CheckService("youtube", listOf(listOf(VIDEO)))),
                engine = engine, checks = checks, network = "wifi",
                networkId = {
                    seen += checks.read().status?.trying
                    if (records.size == 2) lab.end()
                    "wifi/1"
                },
                control = { Probe.ONLINE },
            )
            assertEquals(CheckState.STOPPED, lab.run())
            assertTrue("the app sees what is going on", "p1" in seen)
        }
        assertEquals(CheckState.STOPPED, checks.read().status?.state)
        assertEquals(2, records.size)
        assertEquals("nothing finished, nothing claimed", 0, checks.read().checks.size)
    }

    private companion object {
        const val VIDEO = "rr3---sn-8ph2xajvh-gufz.googlevideo.com"
        const val SERVER = "192.0.2.1"
        const val DEAD = "192.0.2.9"
    }
    /**
     * CT-I07-17.1 (INV11.25, adversarial CZ-11): a record still landing from the previous attempt
     * is journalled exactly once, but never credited to the next attempt — even when host and
     * strategy coincide (pair retries and rounds ask the same pair again).
     */
    @Test
    fun lateRecordIsLoggedOnceAndNeverCreditedToTheNextAttempt() {
        val pending = LinkedBlockingQueue<ConnectionRecord>()
        pending += ConnectionRecord(
            time = 0L, network = "cellular", service = "youtube", host = VIDEO, proto = "tcp",
            helloBytes = 1, attempts = listOf(Attempt("s1", SERVER, Outcome.OK, 1)),
            firstByteMs = 1, up = 0, down = 0, stall = null, pauseMs = 0, end = ConnectionEnd.SERVER,
        )
        val lost = TcpSocketState(state = 1, acked = 1, received = 0, unacked = 2, retransmits = 5)
        lab(sockets = listOf(lost), pending = pending).use { engine ->
            assertEquals(
                "the stale OK must not become this attempt's answer",
                Outcome.HELLO_LOST,
                engine.attempt("s1", listOf("--split", "7"), "youtube", VIDEO)?.outcome,
            )
        }
        assertEquals("stale record plus this attempt's own, each once", 2, records.size)
        assertEquals(Outcome.OK, records[0].attempts.last().outcome)
        assertEquals(Outcome.HELLO_LOST, records[1].attempts.last().outcome)
    }


    /**
     * CT-I07-21.2 (INV11.27, A1-2): the direct baseline sends the same own ClientHello over a
     * direct socket — an answer counts, a timeout is retried exactly once, a refusal is final.
     * The shared lab() resolve maps names to the TEST-NET fixture address, so this test builds
     * its engine with a loopback resolve instead.
     */
    @Test
    fun directAnswerAsksTheSameHelloAndRetriesOnceAfterTimeout() {
        val hellos = CopyOnWriteArrayList<ByteArray>()
        val answering = ServerSocket(0)
        val silent = ServerSocket(0)
        val accepted = java.util.concurrent.atomic.AtomicInteger(0)
        try {
            Thread {
                val socket = answering.accept()
                socket.soTimeout = 2_000
                val buffer = ByteArray(4096)
                var size = 0
                while (size < buffer.size) {
                    val read = socket.getInputStream().read(buffer, size, buffer.size - size)
                    if (read < 0) break
                    size += read
                    if (size >= 5 && ClientHello.isWhole(buffer.copyOf(size))) break
                }
                hellos += buffer.copyOf(size)
                socket.getOutputStream().write(0x16)
                socket.close()
            }.apply { isDaemon = true; start() }
            Thread {
                while (true) {
                    val socket = try {
                        silent.accept()
                    } catch (_: Exception) {
                        break
                    }
                    accepted.incrementAndGet()
                    Thread {
                        Thread.sleep(1_000)
                        runCatching { socket.close() }
                    }.apply { isDaemon = true; start() }
                }
            }.apply { isDaemon = true; start() }
            LabEngine(
                copies = List(EnginePorts.COPIES) { Copy() },
                tcpState = { _, _ -> emptyList() },
                network = { "cellular" },
                log = records::add,
                answerMs = 200,
                resolve = { listOf(InetAddress.getByName("127.0.0.1")) },
            ).use { engine ->
                assertTrue(engine.directAnswer("direct.example", answering.localPort))
                assertEquals(1, hellos.size)
                assertEquals("direct.example", ClientHello.serverName(hellos.single()))
                assertTrue(ClientHello.isWhole(hellos.single()))
                assertFalse(engine.directAnswer("direct.example", silent.localPort))
                assertEquals("one timeout, one retry", 2, accepted.get())
                val refusedPort = ServerSocket(0).use { it.localPort }
                assertFalse(engine.directAnswer("direct.example", refusedPort))
            }
        } finally {
            answering.close()
            silent.close()
        }
    }

    /** CT-I07-21.3 (INV11.27): a direct-ok write replaces the service's old verdicts wholesale. */
    @Test
    fun directFactReplacesTheServicesOldVerdictsInTheChecksFile() {
        val file = File(Files.createTempDirectory("lab").toFile(), StrategyChecks.FILE)
        val checks = StrategyChecks(file, "17.3")
        val status = CheckStatus("cellular", CheckState.RUNNING, 1_000L, progress = null, trying = null)
        val entry = StrategyPoolEntry("p0", "P0", "-s1", "test")
        checks.write(status, "youtube", listOf(CheckResult(entry, "youtube", Verdict.WORKS, 40)))
        checks.write(status, "youtube", listOf(CheckResult(entry, "youtube", Verdict.UNCLEAR, null)), directOk = true)
        val stored = checks.read().checks.single()
        assertTrue(stored.directOk)
        assertEquals(Verdict.UNCLEAR, stored.verdict)
    }

}
