package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Stall
import io.github.firstagentdev.byezapret.TcpSocketState
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-1.2, CT-I07-1.5 (INV10): what is recorded, and that the journal is bounded and never blocks traffic. */
class ConnectionJournalTest {
    private val folder: File = Files.createTempDirectory("journal").toFile()

    private var now = 1_766_480_400_000L

    private fun record(host: String = "rr1.googlevideo.com", time: Long = now) = ConnectionRecord(
        time = time,
        network = "wifi",
        service = "youtube",
        host = host,
        proto = "tcp",
        helloBytes = 523,
        attempts = listOf(
            Attempt("pool-11", "192.0.2.1", Outcome.HELLO_LOST, 5120, listOf(TcpSocketState(1, 1, 0, 1, 4))),
        ),
        firstByteMs = null,
        up = 523,
        down = 0,
        stall = Stall.RECORD,
        pauseMs = 6_000,
        end = ConnectionEnd.APP,
    )

    private fun journal(directory: File = folder, maxFileBytes: Long = ConnectionJournal.MAX_FILE_BYTES) =
        ConnectionJournal(directory, { now }, ZoneOffset.ofHours(3), maxFileBytes)

    private fun lines(directory: File = folder) = ConnectionJournal.read(directory).map(::JSONObject)

    /**
     * CT-I07-12.1b (INV14.2, B16/P14): the closing batch does not prune - housekeeping never sits on
     * the shutdown path. A running journal prunes exactly as before. The writer is parked in a long
     * poll, so the interrupt from close() deterministically makes the next batch the closing one;
     * a pending counter line keeps that batch non-empty, which is when prune would run.
     */
    @Test
    fun closingDoesNotPruneButARunningJournalDoes() {
        val dir = Files.createTempDirectory("journal-prune").toFile()
        val current = File(dir, "connections.jsonl")
        val oldLine = JSONObject().put("time", "2000-01-01T00:00:00+03:00").put("old", 1).toString()
        fun flushed(marker: String = "rr1.googlevideo.com") {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                if (current.isFile && current.readText().contains(marker)) return
                Thread.sleep(10)
            }
            throw AssertionError("the record never reached the file")
        }
        val parked = ConnectionJournal(dir, { now }, ZoneOffset.ofHours(3), ConnectionJournal.MAX_FILE_BYTES, 3_600_000)
        parked.start()
        parked.selected(record())
        flushed() // the first batch pruned (nothing old yet) and stamped the next prune a day out
        current.appendText(oldLine + "\n")
        parked.other(Outcome.OK, 1, 0) // a counter line is due in the closing batch
        now += TimeUnit.DAYS.toMillis(2) // pruning is due again, on the next running batch
        parked.close()
        assertTrue("the closing batch left housekeeping alone", current.readText().contains("\"old\":1"))
        val second = journal(dir).apply { start() }
        second.selected(record(host = "fresh.googlevideo.com"))
        flushed("fresh.googlevideo.com") // a running batch: this one prunes
        second.close()
        assertFalse("a running journal prunes as before", current.readText().contains("\"old\":1"))
    }

    /** CT-I07-12.1c (INV14.3, B16/P15): the tail read returns whole last lines, oldest first. */
    @Test
    fun readTailKeepsOnlyTheLastWholeLines() {
        val dir = Files.createTempDirectory("journal-tail").toFile()
        fun line(n: Int) = JSONObject().put("n", n).put("pad", "xxxxxxxxxx").toString()
        File(dir, "connections.1.jsonl").writeText((1..4).map(::line).joinToString("\n", postfix = "\n"))
        File(dir, "connections.jsonl").writeText((5..8).map(::line).joinToString("\n", postfix = "\n"))
        val each = (line(1).length + 1).toLong()
        // Two and a half lines of the current file: the cut line is dropped, never shown halved.
        assertEquals(listOf(line(7), line(8)), ConnectionJournal.readTail(dir, each * 2 + each / 2))
        assertEquals("a limit above the size reads everything", (1..8).map(::line), ConnectionJournal.readTail(dir, each * 100))
    }

    @Test
    fun writesOneRecordPerSelectedConnectionWithAClosedOutcome() {
        val lost = TcpSocketState(state = 1, acked = 1, received = 0, unacked = 1, retransmits = 4)
        val delivered = TcpSocketState(state = 1, acked = 5_000, received = 0, unacked = 0, retransmits = 0)
        val connecting = TcpSocketState(state = 2, acked = 0, received = 0, unacked = 1, retransmits = 2)
        val names = listOf("ok", "refused", "lost", "silent", "blind", "reset", "alert", "stub", "left", "http")
        fun ip(name: String) = "192.0.2.${names.indexOf(name) + 1}"
        RelayBench(
            dns = { host -> if (host.startsWith("dead")) throw UnknownHostException(host) else listOf(InetAddress.getByName(ip(host.substringBefore('.')))) },
            sockets = { address ->
                when (address.hostAddress) {
                    ip("lost") -> listOf(lost)
                    ip("silent"), ip("reset") -> listOf(delivered)
                    ip("refused") -> listOf(connecting)
                    else -> emptyList()
                }
            },
        ).use { bench ->
            bench.engine.apply {
                refuse += ip("refused")
                silent += listOf("lost", "silent", "blind", "left").map(::ip)
                cut += ip("reset")
                cutDelayMs = 100
                answers[ip("alert")] = RelayBench.record(21, 2)
                answers[ip("stub")] = "HTTP/1.1 200 OK".toByteArray()
                answers[ip("http")] = "HTTP/1.1 200 OK".toByteArray()
            }

            fun outcome(name: String, patienceMs: Long = 0, first: ByteArray? = null): ConnectionRecord {
                val host = "$name.googlevideo.com"
                val (socket, code) = bench.connect(host)
                socket.use {
                    if (code == 0) {
                        it.getOutputStream().write(first ?: RelayBench.hello(host))
                        if (patienceMs == 0L) it.getInputStream().read() else Thread.sleep(patienceMs)
                    }
                }
                return bench.record().also { record -> assertEquals(host, record.host) }
            }

            assertEquals(Outcome.OK, outcome("ok").attempts.single().outcome)
            assertEquals(Outcome.DNS, outcome("dead").attempts.single().outcome)
            assertEquals(Outcome.ENGINE_REFUSED, outcome("refused").attempts.single().outcome)
            assertEquals(Outcome.HELLO_LOST, outcome("lost", patienceMs = 2_200).attempts.single().outcome)
            assertEquals(Outcome.SILENT, outcome("silent", patienceMs = 2_200).attempts.single().outcome)
            assertEquals("no kernel data", Outcome.NO_REPLY, outcome("blind", patienceMs = 2_200).attempts.single().outcome)
            assertEquals(Outcome.RESET, outcome("reset").attempts.single().outcome)
            assertEquals(Outcome.ALERT, outcome("alert").attempts.single().outcome)
            assertEquals(Outcome.NOT_TLS, outcome("stub").attempts.single().outcome)
            assertEquals("the app left early", Outcome.CANCELLED, outcome("left", patienceMs = 100).attempts.single().outcome)
            assertEquals("plain HTTP proves nothing", Outcome.UNKNOWN, outcome("http", first = "GET / HTTP/1.1".toByteArray()).attempts.single().outcome)

            val byAddress = RelayBench.hello("rr5.googlevideo.com")
            bench.connect(ip("ok")).first.use { it.getOutputStream().write(byAddress); it.getInputStream().read() }
            assertEquals("an address is recognised by the server name", "rr5.googlevideo.com", bench.record().host)

            bench.connect("ok.example.com").first.use { it.getOutputStream().write(RelayBench.hello("ok.example.com")); it.getInputStream().read() }
            assertEquals("another site is only counted", Outcome.OK, bench.others.poll(5, TimeUnit.SECONDS)?.first)
            bench.greet().use { it.getInputStream().read() }
            assertEquals("a health check is not a connection", null, bench.records.poll(300, TimeUnit.MILLISECONDS))
            assertEquals(emptyList<Throwable>(), bench.failures.toList())
        }
    }

    @Test
    fun staysBoundedCountsLossesAndNeverBlocksTraffic() {
        val stuck = journal()
        val started = System.nanoTime()
        repeat(ConnectionJournal.QUEUE_SIZE + 10) { stuck.selected(record()) } // the writer is not running yet
        assertTrue("a full queue must not block", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000)
        stuck.start()
        stuck.close()
        assertEquals("every record that did not fit is counted", 10L, lines().sumOf { it.optLong("lost") })
        assertEquals(ConnectionJournal.QUEUE_SIZE, lines().count { it.has("service") })

        val small = File(folder, "small")
        repeat(20) { round ->
            journal(small, maxFileBytes = 10_000).apply {
                start()
                repeat(10) { selected(record(host = "host-$round.googlevideo.com")) }
                close()
            }
        }
        val files = small.listFiles().orEmpty()
        assertTrue("only two files are kept: ${files.map { it.name }}", files.size in 1..2)
        assertTrue("80 KB were written, two files of 10 KB plus one batch are kept", files.sumOf { it.length() } < 30_000)
        assertEquals("the newest records stay", "host-19.googlevideo.com", lines(small).last().getString("host"))
    }

    @Test
    fun forgetsRecordsOlderThanSevenDays() {
        journal().apply { start(); selected(record("old.googlevideo.com")); close() }
        now += TimeUnit.DAYS.toMillis(8)
        journal().apply {
            start()
            selected(record("new.googlevideo.com"))
            // CT-I07-12.1 (INV14.2): the closing batch only flushes now, so the prune lands in a
            // running batch - wait until the new record (and the prune before it) hit the file.
            val file = File(folder, "connections.jsonl")
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline && !(file.isFile && file.readText().contains("new.googlevideo.com"))) Thread.sleep(10)
            close()
        }
        assertEquals(listOf("new.googlevideo.com"), lines().map { it.getString("host") })
    }

    @Test
    fun recordHasThePathAndOtherSitesAreOnlyCounted() {
        journal().apply {
            start()
            selected(record())
            other(Outcome.OK, up = 100, down = 2_000)
            other(Outcome.RESET, up = 50, down = 0)
            other(Outcome.DNS, up = 0, down = 0) // the network's fault, not the strategy's
            other(Outcome.NO_TCP, up = 0, down = 0)
            close()
        }
        val record = lines().single { it.has("service") }
        assertEquals("2025-12-23T12:00:00+03:00", record.getString("time"))
        assertEquals("record", record.getString("stall"))
        assertFalse("no answer: the field is absent", record.has("first_byte_ms"))
        val attempt = record.getJSONArray("attempts").getJSONObject(0)
        assertEquals("hello-lost", attempt.getString("outcome"))
        assertEquals(1, attempt.getJSONArray("tcp").getJSONObject(0).getInt("unacked"))

        val other = lines().single { it.has("other") }.getJSONObject("other")
        assertEquals("connections, ok, failed, up, down", listOf(4L, 1L, 1L, 150L, 2_000L),
            listOf("connections", "ok", "failed", "up", "down").map(other::getLong))

        assertTrue(ConnectionJournal.clear(folder))
        journal().apply { start(); quicClosed(); quicClosed(); close() }
        val quic = lines().single().getJSONObject("other")
        assertEquals("closed QUIC alone is worth a line", listOf(2L, 0L), listOf("quic_closed", "connections").map(quic::getLong))
    }
}
