package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgH2MediaTransport
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import java.io.IOException
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-32: "the edge accepted the POST and answered nothing" must be a failure of ours within seconds,
 * not a 65 s patience. The rc6 LTE journal recorded 83 such sessions with `down=0` and no fault at
 * all: the chain never learned the route was dead, so it never fell back to CF_WS.
 */
class TgSilentPostTest {

    /**
     * The silence deadline is a constant, not behaviour, and this harness stubs okhttp
     * (`OkHttpClient.newCall` throws), so the watchdog itself cannot be witnessed here. What is asserted
     * is the contract the rc6 run violated: a POST may not be granted more patience than the client
     * gives it. The slot wait stays at upstream parity (65 s) on purpose - see DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS.
     */
    @Test
    fun theSilenceDeadlineIsShorterThanTheClientsPatience() {
        assertTrue(
            "a POST may not outlive the client's patience (rc6: 65 s vs 3-14 s)",
            TgH2MediaTransport.DEFAULT_FIRST_BYTE_TIMEOUT_MS in 1..10_000,
        )
        assertTrue(
            "the silence deadline must be shorter than the client's patience, whatever it is set to",
            TgH2MediaTransport.DEFAULT_FIRST_BYTE_TIMEOUT_MS < TgH2MediaTransport.DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS,
        )
    }

    @Test
    fun aRejectedSocketHasNoTransportFault() {
        val dir = Files.createTempDirectory("tg-journal").toFile()
        val journal = TgJournal(dir)
        journal.record(
            TgSessionSummary(
                dcIdx = 2,
                transportKind = null,
                bytesClientToUpstream = 0,
                bytesUpstreamToClient = 0,
                error = "Client closed before 64-byte obf2 init",
                closedBy = TgSessionCloseCause.CLIENT_EOF,
                rejectReason = TgRejectReason.CLOSED_BEFORE_INIT,
            ),
        )
        journal.flush()
        val line = TgJournal.read(dir).first { it.contains("CLOSED_BEFORE_INIT") }
        assertNull("a rejected socket never reached a transport", JSONObject(line).opt("fault"))
        dir.deleteRecursively()
    }

    @Test
    fun aRunClosesOnceWithTheGenerationItStartedWith() {
        val dir = Files.createTempDirectory("tg-journal").toFile()
        val journal = TgJournal(dir)
        journal.recordRun("start", 1)
        journal.recordRun("stop", 2)
        journal.recordRun("stop", 2)
        val stops = TgJournal.read(dir).map { JSONObject(it) }.filter { it.optString("run") == "stop" }
        assertEquals("one run, one stop marker", 1, stops.size)
        assertEquals("the stop reports the run it closes", 1, stops.single().optInt("gen"))
        assertEquals("the current generation stays visible", 2, stops.single().optInt("gen_now"))
        dir.deleteRecursively()
    }

    @Test
    fun aNetCheckLineDoesNotDisturbTheSummary() {
        val dir = Files.createTempDirectory("tg-journal").toFile()
        val journal = TgJournal(dir)
        journal.recordNetCheck(0, "cf.example", """[{"probe":"tls_post","ttfb":6000,"total":6000,"err":"timeout"}]""")
        val lines = TgJournal.read(dir)
        val netChecks = lines.filter { it.contains("\"netcheck\"") }
        assertEquals("one netcheck line, plus the legend", 1, netChecks.size)
        assertNotNull(JSONObject(netChecks.single()).optJSONObject("netcheck"))
        val summary = TgJournalSummary.of(lines, 0L)
        assertEquals("a probe is not a session", 0, summary.sessions)
        assertFalse(netChecks.single().contains("secret"))
        assertFalse("F1: the line names no domain", netChecks.single().contains("cf.example"))
        dir.deleteRecursively()
    }
}
