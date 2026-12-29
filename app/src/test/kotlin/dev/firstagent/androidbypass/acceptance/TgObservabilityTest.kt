package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgCrashTrace
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgProcessExit
import io.github.firstagentdev.byezapret.TgProcessExitRecord
import io.github.firstagentdev.byezapret.TgRelayIntentFlag
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgStaleLinkHint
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

    /**
     * rc13, found in the owner's 2026-12-27 journal (17): the app died three times and the next
     * `start` carried no `prev_unclean` at all. The reason was this instrument, not the app being
     * clean: `beat` lines carry a `run` key too, and the reader took the last line that had one - a
     * beat written 30 s into a run hid the fact that the run never closed. A liveness marker is not
     * a closing marker.
     */
    @Test
    fun aBeatDoesNotHideAnUncleanDeath() {
        val dir = tempDir()
        TgJournal(dir).apply {
            recordRun("start", 1)
            recordBeat(generation = 1, mainStallMs = 0L, heapMb = 8L)
            recordBeat(generation = 1, mainStallMs = 0L, heapMb = 9L)
            flush()
        }
        val previousStart = TgJournal(dir).recordRun("start", 1)
        TgJournal(dir).flush()
        assertTrue("the previous run never closed: its start time is evidence", previousStart != null && previousStart > 0L)
        val last = TgJournal.read(dir).map { JSONObject(it) }.last { it.optString("run") == "start" }
        assertTrue("two beats must not make a death look like a clean close", last.optBoolean("prev_unclean"))
        dir.deleteRecursively()
    }

    /**
     * rc13: a connection that fails inside our code is a `session` line with `LOCAL_ERROR` - not an
     * escaping exception. Before this the default uncaught handler (rc11, L6) ended the process, so one
     * bad socket could kill the relay; the shape is pinned here because the service is not on the JVM
     * class path and this is the part of it that can be witnessed.
     */
    @Test
    fun anInternalSessionFaultIsAnOrdinaryLocalErrorLine() {
        val bare = TgSessionSummary.internal("NullPointerException", "")
        assertEquals("we know only that we failed", TgSessionCloseCause.LOCAL_ERROR, bare.closedBy)
        assertNull("the fault claims no upstream", bare.dcIdx)
        assertNull(bare.transportKind)
        assertEquals(0L, bare.bytesClientToUpstream)
        assertEquals("no trailing colon when there is no message", "internal: NullPointerException", bare.error)

        val withText = TgSessionSummary.internal("IllegalStateException", "socket closed")
        assertEquals("internal: IllegalStateException: socket closed", withText.error)
        assertEquals(TgSessionCloseCause.LOCAL_ERROR, withText.closedBy)
        assertNull("a fault is not a reject: the storm counters must not absorb it", withText.rejectReason)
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
    fun aTrimLevelIsOneLineAndNotASession() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordTrim(15)
        val lines = TgJournal.read(dir).map { JSONObject(it) }
        assertEquals(15, lines.single { it.has("trim") }.getInt("trim"))
        assertEquals("a trim is not a session", 0, TgJournalSummary.of(TgJournal.read(dir), 0L).sessions)
        dir.deleteRecursively()
    }

    /**
     * CT-I07-23.12 (INV19, A2): identical route decisions coalesce within the window - one line,
     * then the suppressed count rides on the next line after the window passes.
     */
    @Test
    fun routeDecisionsCoalesceWithinWindow() {
        val dir = tempDir()
        var now = 1_000L
        val journal = TgJournal(dir, clock = { now })
        repeat(50) { journal.recordRouteDecision("proven dead: dc2") }
        var lines = TgJournal.read(dir).filter { it.contains("\"route_dec\"") }
        assertEquals("one line for fifty identical decisions", 1, lines.size)

        now += TgJournal.ROUTE_DEC_MIN_MS
        journal.recordRouteDecision("proven dead: dc2")
        lines = TgJournal.read(dir).filter { it.contains("\"route_dec\"") }
        assertEquals(2, lines.size)
        assertEquals(49, JSONObject(lines[1]).getInt("route_dec_suppressed"))
        dir.deleteRecursively()
    }

    /**
     * CT-I07-23.13 (INV15): with live traffic flowing and BAD_INIT dominant, the hint fires with
     * the concrete deletion path - the working entry is fine, a stale one storms beside it.
     * Thresholds (50, two thirds) are the old ones; live==0 keeps the old wording.
     */
    @Test
    fun staleHintFiresWithLiveTrafficWhenBadInitDominates() {
        val stale = mapOf(io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT to 500)
        assertEquals(
            TgStaleLinkHint.STALE_ENTRY_ALONGSIDE_LIVE,
            TgStaleLinkHint.choose(stale, liveSessions = 3),
        )
        assertTrue(
            "the variant names the concrete path",
            TgStaleLinkHint.text(TgStaleLinkHint.STALE_ENTRY_ALONGSIDE_LIVE)
                .contains("Настройки → Данные и память → Настройки прокси"),
        )
        assertNull(
            "too few rejects stay silent even with live traffic",
            TgStaleLinkHint.choose(mapOf(io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT to 10), liveSessions = 3),
        )
        assertNull(
            "only the old-secret shape gets the alongside-live variant",
            TgStaleLinkHint.choose(mapOf(io.github.firstagentdev.byezapret.TgRejectReason.TLS_HELLO to 500), liveSessions = 3),
        )
        assertEquals(
            "no live traffic: the previous wording keeps its place",
            TgStaleLinkHint.STALE_DD_LINK,
            TgStaleLinkHint.choose(stale, liveSessions = 0),
        )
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

    // ---- storm instrumentation: the refusal cause ------------------------------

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


    // CT-I07-23.14 (INV10): the storm-owner instrument is rolled back - the platform never names a
    // foreign loopback socket on the target device (every journal sample was uid:-1). The shade's
    // reject window keeps counting rate and reasons without it.
    @Test
    fun rejectWindowRecordsReasonsWithoutOwnerSampling() {
        var now = 1_000L
        val window = io.github.firstagentdev.byezapret.TgRejectWindow(clock = { now })
        repeat(3) { window.record(io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT) }
        window.record(io.github.firstagentdev.byezapret.TgRejectReason.TLS_HELLO)
        assertEquals(4, window.lastMinute())
        assertEquals(3, window.reasons()[io.github.firstagentdev.byezapret.TgRejectReason.BAD_INIT])
        assertEquals(1, window.reasons()[io.github.firstagentdev.byezapret.TgRejectReason.TLS_HELLO])
        assertEquals(4L, window.total())
    }


    // ---- L1 (round-2 review): a dead listener closes the run, a dead process does not ---------

    @Test
    fun aListenerDeathClosesTheRunWithoutCallingTheProcessDead() {
        val dir = tempDir()
        TgJournal(dir).apply {
            recordRun("start", 1)
            // L1: an accept loop that ends on its own (EMFILE after a storm, a socket error) is a dead
            // listener, not a dead process - the run has to be closed, or the next start lies about a kill.
            recordRunDied("Too many open files", 1)
            flush()
        }
        val next = TgJournal(dir)
        val previousStartMs = next.recordRun("start", 2)
        next.flush()
        assertNull("a died run is closed, not unclean", previousStartMs)
        val lines = TgJournal.read(dir).map { JSONObject(it) }
        val died = lines.single { it.optString("run") == "died" }
        assertEquals("the cause is the whole point of the line", "Too many open files", died.getString("why"))
        assertEquals(1, died.getInt("gen"))
        val second = lines.last { it.optString("run") == "start" }
        assertNull("a dead listener must not read as a dead process", second.opt("prev_unclean"))
        assertEquals("a marker is not a session", 0, TgJournalSummary.of(TgJournal.read(dir), 0L).sessions)
        dir.deleteRecursively()
    }

    @Test
    fun anUncleanRunHandsTheNextStartTheMomentToExplain() {
        val dir = tempDir()
        TgJournal(dir, clock = { 1_000L }).apply {
            recordRun("start", 1)
            flush()
        }
        val next = TgJournal(dir, clock = { 5_000L })
        val previousStartMs = next.recordRun("start", 2)
        next.flush()
        assertEquals("the caller now knows which window to ask the platform about", 1_000L, previousStartMs)
        val flagged = TgJournal.read(dir).map { JSONObject(it) }
            .last { it.optString("run") == "start" }
        assertTrue(flagged.optBoolean("prev_unclean"))
        dir.deleteRecursively()
    }

    // ---- F-rc11-3 (round-2 review): the platform's own exit reason ----------------------------

    @Test
    fun aProcessExitLineCarriesAPlatformReasonAndIsNotASession() {
        val dir = tempDir()
        val journal = TgJournal(dir)
        journal.recordProcessExit(TgProcessExitRecord(1_700_000_000_000L, 5, "io.example", 100, "killed"))
        journal.recordProcessExit(null)
        val exits = TgJournal.read(dir).map { JSONObject(it) }
            .mapNotNull { it.optJSONObject("exit") }
        assertEquals("a native crash was invisible to the crash handler", "CRASH_NATIVE", exits[0].getString("reason"))
        assertEquals(1_700_000_000_000L, exits[0].getLong("ts"))
        assertEquals("io.example", exits[0].getString("proc"))
        assertEquals("on API 29 there is nothing to ask, and the file says so", "NOT_REPORTED", exits[1].getString("reason"))
        assertEquals("an exit record is not a session", 0, TgJournalSummary.of(TgJournal.read(dir), 0L).sessions)
        dir.deleteRecursively()
    }

    @Test
    fun theExitReasonVocabularyCoversWhatThePlatformCanSay() {
        assertEquals("LOW_MEMORY", TgProcessExit.reasonName(3))
        assertEquals("CRASH_NATIVE", TgProcessExit.reasonName(5))
        assertEquals("ANR", TgProcessExit.reasonName(6))
        assertEquals("USER_REQUESTED", TgProcessExit.reasonName(10))
        assertEquals("FREEZER", TgProcessExit.reasonName(13))
        assertEquals("a code we do not know is not guessed at", "UNKNOWN", TgProcessExit.reasonName(99))
    }

    @Test
    fun theExitRecordIsTheNewestOneOfOurOwnProcess() {
        val records = listOf(
            TgProcessExitRecord(100L, 2, "io.example", 100, null),
            TgProcessExitRecord(300L, 3, "io.example:lab", 100, null),
            TgProcessExitRecord(200L, 6, "io.example", 100, null),
        )
        val picked = TgProcessExit.pick(records, "io.example", 0L)
        assertEquals(
            "another process of the same package dies routinely and would name the wrong cause",
            200L,
            picked?.timestampMs ?: -1L,
        )
        assertEquals("ANR", TgProcessExit.reasonName(picked?.reason ?: -1))
        assertNull(
            "a record older than the run that died explains nothing",
            TgProcessExit.pick(records, "io.example", 250L),
        )
        assertEquals(
            "a record the platform did not name is still better than silence",
            300L,
            TgProcessExit.pick(records, null, 0L)?.timestampMs ?: -1L,
        )
    }

    // ---- F-rc11-1/F-rc11-4 (round-2 review): what the beat measures ---------------------------

    @Test
    fun theBeatSeparatesAFrozenThreadFromADeviceThatSlept() {
        val dir = tempDir()
        TgJournal(dir).recordBeat(generation = 5, mainStallMs = 0L, heapMb = 16L, sleepMs = 98_000L)
        val line = JSONObject(TgJournal.read(dir).single { it.contains("\"beat\"") })
        assertEquals("a healthy main thread misses no tick", 0L, line.getLong("main_stall_ms"))
        assertEquals("and a device that slept says so instead", 98_000L, line.getLong("sleep_ms"))
        dir.deleteRecursively()
    }

    @Test
    fun theLegendNamesEveryFieldAReaderWillMeet() {
        val dir = tempDir()
        TgJournal(dir).recordRouteDecision("marker")
        val legend = TgJournal.read(dir).first()
        for (field in listOf("beat", "sleep_ms", "main_stall_ms", "died", "prev_unclean", "fatal", "exit", "trim", "route_dec", "netcheck", "rollup", "probe")) {
            assertTrue("F-rc11-2: the legend must explain `$field`", legend.contains(field))
        }
        dir.deleteRecursively()
    }

    // ---- L7 (round-2 review): restore only what the owner had switched on --------------------

    @Test
    fun theRelayIntentFlagRestoresOnlyWhatWasOn() {
        var stored: String? = null
        val flag = TgRelayIntentFlag(read = { stored }, write = { stored = it })
        assertFalse("a fresh install restores nothing", flag.shouldRestore())
        flag.markActive()
        assertTrue("a killed process leaves the relay the owner had on", flag.shouldRestore())
        flag.markStopped()
        assertFalse("an explicit stop is the owner's decision, not a death", flag.shouldRestore())
        stored = "garbage"
        assertFalse("an unreadable value is not a reason to start a proxy", flag.shouldRestore())
    }
}
