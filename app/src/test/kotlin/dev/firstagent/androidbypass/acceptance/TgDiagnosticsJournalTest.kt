package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionFault
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgStaleLinkHint
import io.github.firstagentdev.byezapret.TgTransportKind
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-28 / CZ-30 witnesses (партия 4), derived from the 2026-12-26 journal: the file could not say which
 * network a session ran on, how long it lived, what kind of upstream failure it hit, or whether the relay
 * was restarted in between - and the shade said "rejects: N" while the rejects were naming the mistake.
 */
class TgDiagnosticsJournalTest {
    private var now = 1_800_000_000_000L

    private fun journal(dir: File, extended: Boolean = false, net: String? = "cellular"): TgJournal =
        TgJournal(
            directory = dir,
            clock = { now },
            networkLabel = { net },
            extended = extended,
        )

    private fun tempDir(): File = Files.createTempDirectory("tg-diag").toFile()

    private fun lines(dir: File): List<String> = TgJournal.read(dir).filter { it.isNotBlank() }

    private fun session(
        closed: TgSessionCloseCause = TgSessionCloseCause.CLIENT_EOF,
        error: String? = null,
        bytesDown: Long = 1024,
        durationMs: Long = 2500,
        reject: TgRejectReason? = null,
    ) = TgSessionSummary(
        dcIdx = 2,
        transportKind = if (reject == null) TgTransportKind.CF_WS else null,
        bytesClientToUpstream = 100,
        bytesUpstreamToClient = bytesDown,
        error = error,
        closedBy = closed,
        setupMs = 250,
        rejectReason = reject,
        durationMs = durationMs,
    )

    @Test
    fun aSessionLineCarriesNetworkDurationAndTheClassOfTheUpstreamFailure() {
        val dir = tempDir()
        journal(dir).record(
            session(
                closed = TgSessionCloseCause.UPSTREAM_ERROR,
                error = "u2c: CF /api HTTP 429",
                bytesDown = 0,
                durationMs = 8123,
            ),
        )
        val line = JSONObject(lines(dir).last { it.contains("\"closed\"") })
        assertEquals(8123L, line.getLong("dur"))
        assertEquals("cellular", line.getString("net"))
        assertEquals("HTTP_STATUS", line.getString("fault"))
        assertEquals("UPSTREAM_ERROR", line.getString("closed"))
    }

    @Test
    fun aCleanSessionHasNoInventedFault() {
        val dir = tempDir()
        journal(dir).record(session())
        val line = JSONObject(lines(dir).last { it.contains("\"closed\"") })
        assertFalse("a clean EOF must not carry a fault", line.has("fault"))
    }

    @Test
    fun runMarkersAndRouteDecisionsAreRecordedButNeverCountedAsSessions() {
        val dir = tempDir()
        val journal = journal(dir)
        journal.recordRun("start", 3)
        journal.recordRouteDecision("DIRECT_WS dc=2 proven dead after 3 failures: cooldown 300s")
        journal.record(session())
        journal.recordRun("stop", 3)

        val all = lines(dir)
        val started = all.map { JSONObject(it) }.first { it.has("run") && it.getString("run") == "start" }
        assertEquals(3, started.getInt("gen"))
        assertEquals("cellular", started.getString("net"))
        assertFalse("extended is off in this run", started.getBoolean("ext"))
        assertTrue(all.any { JSONObject(it).has("route_dec") })

        val summary = TgJournalSummary.of(all, sinceMs = 0L)
        assertEquals("only the real session may be counted", 1, summary.sessions)
    }

    @Test
    fun theExtendedSwitchChangesVerbosityOnly() {
        val quiet = tempDir()
        val loud = tempDir()
        val quietJournal = journal(quiet, extended = false)
        val loudJournal = journal(loud, extended = true)
        repeat(40) {
            quietJournal.record(session(reject = TgRejectReason.BAD_INIT))
            loudJournal.record(session(reject = TgRejectReason.BAD_INIT))
        }
        quietJournal.flush()
        loudJournal.flush()

        val quietLines = lines(quiet).count { it.contains("\"rolled\"") || it.contains("\"rollup\"") }
        val loudLines = lines(loud).count { it.contains("\"reason\":\"BAD_INIT\"") }
        assertEquals("default keeps the storm as one rollup", 1, quietLines)
        assertEquals("extended keeps the rejects verbatim", 40, loudLines)

        // The facts a run is judged by are identical in both files.
        for (dir in listOf(quiet, loud)) {
            val summary = TgJournalSummary.of(lines(dir), sinceMs = 0L)
            assertEquals(40, summary.rejected)
        }
    }

    @Test
    fun extendedAddsTheCensoredErrorTextAndDefaultDoesNot() {
        val quiet = tempDir()
        val loud = tempDir()
        journal(quiet).record(session(closed = TgSessionCloseCause.UPSTREAM_ERROR, error = "CF /api HTTP 502"))
        journal(loud, extended = true)
            .record(session(closed = TgSessionCloseCause.UPSTREAM_ERROR, error = "CF /api HTTP 502"))
        assertFalse(lines(quiet).last().contains("\"err\""))
        assertTrue(lines(loud).last().contains("\"err\""))
    }

    @Test
    fun faultClassForTheFailuresWeActuallySaw() {
        assertEquals(TgSessionFault.HTTP_STATUS, TgSessionFault.classify("u2c: CF /api HTTP 429"))
        assertEquals(TgSessionFault.LOCAL_CAPACITY, TgSessionFault.classify("H2 media slot timeout"))
        assertEquals(TgSessionFault.TIMEOUT, TgSessionFault.classify("H2 media stream failed: timeout"))
        assertEquals(TgSessionFault.RESET, TgSessionFault.classify("u2c: connection reset by peer"))
        assertEquals(TgSessionFault.OTHER, TgSessionFault.classify("something this build never saw"))
        assertNull("a clean close has no fault", TgSessionFault.classify(null))
    }

    @Test
    fun theHintNamesTheMistakeOnlyWhenTheEvidenceIsClear() {
        val stale = mapOf(TgRejectReason.BAD_INIT to 500)
        assertEquals(TgStaleLinkHint.STALE_DD_LINK, TgStaleLinkHint.choose(stale, liveSessions = 0))
        assertEquals(
            TgStaleLinkHint.LEGACY_EE_ENTRY,
            TgStaleLinkHint.choose(mapOf(TgRejectReason.TLS_HELLO to 500), liveSessions = 0),
        )
        assertEquals(
            TgStaleLinkHint.HTTP_CLIENT_STORM,
            TgStaleLinkHint.choose(mapOf(TgRejectReason.HTTP_CLIENT to 500), liveSessions = 0),
        )
        assertNull(
            "too few rejects to accuse anyone",
            TgStaleLinkHint.choose(mapOf(TgRejectReason.BAD_INIT to 10), liveSessions = 0),
        )
        // CT-I07-23.13 supersedes the old silence here: with traffic flowing and BAD_INIT
        // dominant, the working entry coexists with a storming stale one - name it, with the path.
        assertEquals(
            TgStaleLinkHint.STALE_ENTRY_ALONGSIDE_LIVE,
            TgStaleLinkHint.choose(stale, liveSessions = 2),
        )
        assertNull(
            "no clear majority: do not guess",
            TgStaleLinkHint.choose(
                mapOf(TgRejectReason.BAD_INIT to 30, TgRejectReason.CLOSED_BEFORE_INIT to 20),
                liveSessions = 0,
            ),
        )
        for (hint in TgStaleLinkHint.entries) {
            assertTrue(hint.name, TgStaleLinkHint.text(hint).isNotBlank())
        }
    }
}
