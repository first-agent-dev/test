package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Attempt
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.ConnectionRecord
import io.github.firstagentdev.byezapret.ConnectionSummary
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.PathSummary
import io.github.firstagentdev.byezapret.Stall
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSummaryTest {
    /** CT-I07-1.7 / TEST-I07-1.7 (INV10). */
    @Test
    fun countsPathsPerServiceNetworkAndStrategyFromTheJournal() {
        val directory = Files.createTempDirectory("journal").toFile()
        write(directory, at = 1_000, listOf(record(Outcome.OK))) // older than the period
        write(
            directory,
            at = 100_000,
            listOf(
                record(Outcome.OK),
                record(Outcome.OK, stall = Stall.IDLE), // healthy silence is not a failure
                record(Outcome.OK, stall = Stall.RECORD),
                record(Outcome.OK, stall = Stall.ANSWER),
                record(Outcome.HELLO_LOST),
                record(Outcome.NO_TCP),
                record(Outcome.OK, firstTry = Outcome.NO_TCP), // the second address worked
                record(Outcome.CANCELLED),
                record(Outcome.UNKNOWN, proto = "udp"),
                record(Outcome.OK, strategy = "pool-12"),
                record(Outcome.SILENT, network = "cellular"),
                record(Outcome.OK, service = "discord"),
            ),
        )
        File(directory, "connections.jsonl").appendText("{\"time\":\"2026-") // the engine was killed while writing

        File(directory, "connections.jsonl").appendText("\n{\"lost\":3,\"time\":\"2026-12-23T10:00:00Z\"}\n{\"lost\":4,\"time\":\"2026-12-23T10:01:00Z\"}\n")
        // Two lines grown together: the time is readable, the rest is not.
        File(directory, "connections.jsonl").appendText("{\"service\":\"you{\"lost\":5,\"time\":\"2026-12-23T10:02:00Z\"}\n")

        val summary = ConnectionSummary.of(ConnectionJournal.read(directory), since = 50_000)

        assertEquals(listOf("youtube", "discord"), summary.map { it.service })
        assertEquals(
            listOf(
                PathSummary("wifi", "pool-11", ok = 3, mapOf(ConnectionSummary.STALLED to 2, "hello-lost" to 1), network = mapOf("no-tcp" to 1), unrated = 2),
                PathSummary("wifi", "pool-12", ok = 1, emptyMap(), emptyMap(), unrated = 0),
                PathSummary("cellular", "pool-11", ok = 0, mapOf("silent" to 1), emptyMap(), unrated = 0),
            ),
            summary.first().paths,
        )
        assertEquals("the most frequent failure comes first", ConnectionSummary.STALLED, summary.first().paths.first().failures.keys.first())

        assertEquals("lost records are shown", 7L, ConnectionSummary.lost(ConnectionJournal.read(directory), since = 50_000))

        assertTrue(ConnectionJournal.clear(directory))
        assertEquals(emptyList<String>(), ConnectionJournal.read(directory))
    }

    private fun write(directory: File, at: Long, records: List<ConnectionRecord>) {
        val journal = ConnectionJournal(directory, clock = { at })
        journal.start()
        records.forEach { journal.selected(it.copy(time = at)) }
        journal.close()
    }

    private fun record(
        outcome: Outcome,
        stall: Stall? = null,
        service: String = "youtube",
        network: String = "wifi",
        strategy: String = "pool-11",
        proto: String = "tcp",
        firstTry: Outcome? = null,
    ) = ConnectionRecord(
        time = 0, network, service, host = "example.com", proto, helloBytes = 517,
        attempts = listOfNotNull(firstTry, outcome).map { Attempt(strategy, "10.0.0.1", it, ms = 5) },
        firstByteMs = null, up = 0, down = 0, stall, pauseMs = 0, end = ConnectionEnd.APP,
    )
}
