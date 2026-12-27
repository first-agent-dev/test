package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgCrashTrace
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgPeerOwner
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc11 witnesses for the owner's 2026-12-27 test: the app died three times in eight minutes and the
 * journal could not say why, and 57 642 refused sockets could not say who sent them. Each test here
 * pins one of the facts that were missing.
 */
class TgObservabilityTest {

    private fun tempDir(): File = Files.createTempDirectory("tg-journal").toFile()

    // ---- F1: the netcheck line must never name the domain -------------------------------------

    @Test
    fun aNetCheckLineNamesNoDomain() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordNetCheck(0, "cf.front.example", """[{"probe":"tls_post","ttfb":12,"total":40}]""")
        val line = TgJournal.read(dir).single { it.contains("\"netcheck\"") }
        assertFalse("the journal leaves the phone through a share sheet", line.contains("cf.front.example"))
        val body = JSONObject(line).getJSONObject("netcheck")
        assertEquals("the probe's position identifies it inside one run", 0, body.getInt("idx"))
        assertEquals(
            "eight hex characters: stable across runs, useless as an address",
            8,
            body.getString("fp").length,
        )
        dir.deleteRecursively()
    }

    @Test
    fun aNetCheckLineCensorsAHostNameQuotedInAProbeError() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordNetCheck(
            1,
            "cf.front.example",
            """[{"probe":"tls_post","err":"Unable to resolve host \"cf.front.example\": No address"}]""",
        )
        val line = TgJournal.read(dir).single { it.contains("\"netcheck\"") }
        assertFalse("a DNS failure quotes the host, so the text is censored too", line.contains("cf.front.example"))
        dir.deleteRecursively()
    }

    @Test
    fun aNetCheckLineNeverThrowsOnAGarbagePayload() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        // F3: the journal's contract is that it never breaks its caller.
        journal.recordNetCheck(0, "cf.example", "not a json array")
        journal.recordNetCheck(0, "cf.example", "")
        val lines = TgJournal.read(dir).filter { it.contains("\"netcheck\"") }
        assertEquals("an unreadable payload is still one line, not an exception", 2, lines.size)
        dir.deleteRecursively()
    }

    // ---- F-rc10-1: an unclean end of the previous run is a fact the file can carry -------------

    @Test
    fun aStartAfterAnUnclosedRunSaysSo() {
        val dir = tempDir()
        val first = TgJournal(dir)
        first.recordRun("start", 1)
        first.flush()
        // No stop marker: the process died. A fresh instance is what the next process creates.
        val second = TgJournal(dir)
        second.recordRun("start", 1)
        second.flush()
        val starts = TgJournal.read(dir).map { JSONObject(it) }.filter { it.optString("run") == "start" }
        assertEquals(2, starts.size)
        assertNull("the first run had nothing to compare against", starts[0].opt("prev_unclean"))
        assertTrue("the previous run left no stop marker", starts[1].optBoolean("prev_unclean"))
        dir.deleteRecursively()
    }

    @Test
    fun aStartAfterAClosedRunCarriesNoFlag() {
        val dir = tempDir()
        TgJournal(dir).apply {
            recordRun("start", 1)
            recordRun("stop", 1)
            flush()
        }
        TgJournal(dir).apply {
            recordRun("start", 2)
            flush()
        }
        val last = TgJournal.read(dir).map { JSONObject(it) }.last { it.optString("run") == "start" }
        assertNull("a stopped run is not an unclean one", last.opt("prev_unclean"))
        dir.deleteRecursively()
    }

    // ---- F-rc10-1: liveness, memory and trim --------------------------------------------------

    @Test
    fun theBeatLineCarriesTheThreeFactsADeathNeeds() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordBeat(generation = 3, mainStallMs = 12_345L, heapMb = 64L)
        val line = JSONObject(TgJournal.read(dir).single { it.contains("\"beat\"") })
        assertEquals("a beat is not a start", "beat", line.getString("run"))
        assertEquals(3, line.getInt("gen"))
        assertEquals("a frozen main thread shows up as a gap", 12_345L, line.getLong("main_stall_ms"))
        assertEquals(64L, line.getLong("heap_mb"))
        assertEquals("a beat is not a session", 0, TgJournalSummary.of(TgJournal.read(dir), 0L).sessions)
        dir.deleteRecursively()
    }

    @Test
    fun aTrimLevelAndAStormOwnerAreOneLineEach() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordTrim(15)
        journal.recordRejectOwner(10_123, listOf("org.telegram.messenger"), 41_234, 380)
        val lines = TgJournal.read(dir).map { JSONObject(it) }
        assertEquals(15, lines.single { it.has("trim") }.getInt("trim"))
        val owner = lines.single { it.has("reject_owner") }.getJSONObject("reject_owner")
        assertEquals(10_123, owner.getInt("uid"))
        assertEquals("org.telegram.messenger", owner.getString("pkg"))
        assertEquals(41_234, owner.getInt("port"))
        assertEquals(380, owner.getInt("rate"))
        assertEquals("none of these is a session", 0, TgJournalSummary.of(TgJournal.read(dir), 0L).sessions)
        dir.deleteRecursively()
    }

    // ---- H1: the cap is enforced by every writer, not only by sessions ------------------------

    @Test
    fun aRunThatWritesOnlyMarkersStillGetsPruned() {
        val dir = tempDir()
        val journal = TgJournal(dir, maxBytes = 2_000, pruneEveryMs = 0L)
        repeat(200) { index -> journal.recordRouteDecision("marker $index") }
        val size = File(dir, "tg.jsonl").length()
        assertTrue("a writer of markers alone must not walk past the cap (was $size bytes)", size <= 2_000L * 2)
        dir.deleteRecursively()
    }

    // ---- the crash line itself ---------------------------------------------------------------

    @Test
    fun aFatalLineNamesTheThreadAndCensorsWhatItCarries() {
        val dir = tempDir()
        val failure = IllegalStateException(
            "secret dd0123456789abcdef0123456789abcdef and host cf.front.example leaked",
        )
        val line = TgCrashTrace.lineFor(
            threadName = "tg-relay-session",
            failure = failure,
            atMs = 1_700_000_000_000L,
            secrets = listOf("dd0123456789abcdef0123456789abcdef"),
            sensitiveDomains = listOf("cf.front.example"),
        )
        val fatal = JSONObject(line).getJSONObject(TgCrashTrace.FATAL_FIELD)
        assertEquals("tg-relay-session", fatal.getString("thread"))
        assertEquals("IllegalStateException", fatal.getString("type"))
        assertFalse("INV3: a crash message is censored like every other emission", line.contains("cf.front.example"))
        assertFalse(line.contains("0123456789abcdef"))
        assertTrue("the class path is what the owner needs", fatal.getJSONArray("frames").length() in 0..TgCrashTrace.MAX_FRAMES)
        dir.deleteRecursively()
    }

    @Test
    fun aFatalLineIsWrittenWithALegendAndSurvivesAMissingDirectory() {
        val dir = File(tempDir(), "nested/deeper")
        TgCrashTrace.appendLine(dir, """{"t":1,"fatal":{"type":"OutOfMemoryError"}}""")
        val lines = TgJournal.read(dir)
        assertTrue("a crash path must create its own directory", lines.size >= 1)
        assertTrue("the file stays self-describing for the next reader", TgJournal.read(dir).first().contains("\"meta\""))
        dir.deleteRecursively()
    }

    // ---- storm instrumentation: the refusal cause and the owner ------------------------------

    @Test
    fun aRefusalCarriesACodeFromOurOwnVocabularyAndNeverTheText() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.record(
            io.github.firstagentdev.byezapret.TgSessionSummary(
                dcIdx = null,
                transportKind = null,
                bytesClientToUpstream = 0,
                bytesUpstreamToClient = 0,
                error = "Unsupported MTProto protocol tag",
                closedBy = io.github.firstagentdev.byezapret.TgSessionCloseCause.HANDSHAKE_REJECTED,
                rejectReason = io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT,
            ),
        )
        journal.record(
            io.github.firstagentdev.byezapret.TgSessionSummary(
                dcIdx = null,
                transportKind = null,
                bytesClientToUpstream = 0,
                bytesUpstreamToClient = 0,
                error = "bad init for cf.example with key deadbeef",
                closedBy = io.github.firstagentdev.byezapret.TgSessionCloseCause.HANDSHAKE_REJECTED,
                rejectReason = io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT,
            ),
        )
        journal.flush()
        val lines = TgJournal.read(dir).filter { it.contains("\"reason\"") }
        val coded = lines.map { JSONObject(it) }
        assertEquals("a wrong key and a rule of ours are both `obf2_tag`", "obf2_tag", coded[0].optString("why"))
        assertNull("text that is not one of ours is not written at all", coded[1].opt("why"))
        assertFalse("no raw error text may reach the file", lines.any { "deadbeef" in it || "cf.example" in it })
        dir.deleteRecursively()
    }


    @Test
    fun theOwnerLabelTellsSelfFromAnotherAppFromSilence() {
        assertEquals("a platform that will not say is named as such", TgPeerOwner.UNKNOWN, TgPeerOwner.label(-1, emptyList(), 10_000))
        assertEquals(
            "an app storming its own port is our bug",
            "self:io.github.firstagentdev.byezapret",
            TgPeerOwner.label(10_000, listOf("io.github.firstagentdev.byezapret"), 10_000),
        )
        assertEquals(
            "another app is named by its package",
            "org.telegram.messenger",
            TgPeerOwner.label(10_123, listOf("org.telegram.messenger"), 10_000),
        )
        assertEquals("an unnamed uid is still a lead", "uid:10123", TgPeerOwner.label(10_123, emptyList(), 10_000))
    }
}
