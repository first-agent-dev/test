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
        journal().apply { start(); selected(record("new.googlevideo.com")); close() }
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
