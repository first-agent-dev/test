package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.JournalSharePlan
import io.github.firstagentdev.byezapret.TgAttemptStage
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgRouteClass
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgTransportAttempt
import io.github.firstagentdev.byezapret.TgTransportKind
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** SLICE-I07-15 (INV15): the TG contour keeps its own on-disk journal, shape-only lines. */
class TgJournalTest {

    private fun summary(
        dc: Int = 2,
        closedBy: TgSessionCloseCause = TgSessionCloseCause.CLIENT_EOF,
        up: Long = 100,
        down: Long = 200,
        attempts: List<TgTransportAttempt> = emptyList(),
    ) = TgSessionSummary(
        dcIdx = dc,
        transportKind = TgTransportKind.DIRECT_WS,
        bytesClientToUpstream = up,
        bytesUpstreamToClient = down,
        error = "dial failed for secret.example:443 with key deadbeef",
        closedBy = closedBy,
        setupMs = 42,
        attempts = attempts,
    )

    /**
     * CT-I07-15.1 (INV15.1): a finished session is one JSON line carrying the session and its
     * attempts as enum names and numbers only - never the raw error text, a domain or a secret.
     * The file stays bounded: pruning keeps the newest tail.
     */
    @Test
    fun aFinishedTgSessionIsWrittenAsOneShapeOnlyLine() {
        val dir = Files.createTempDirectory("tgjournal").toFile()
        var now = 1_000L
        val journal = TgJournal(dir, clock = { now })
        journal.record(
            summary(
                closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
                attempts = listOf(
                    TgTransportAttempt(
                        kind = TgTransportKind.DIRECT_WS, succeeded = false, elapsedMs = 30,
                        stage = TgAttemptStage.TLS, route = TgRouteClass.KWS_MAIN,
                    ),
                    TgTransportAttempt(
                        kind = TgTransportKind.CF_WS, succeeded = true, elapsedMs = 55,
                        stage = TgAttemptStage.READY, route = TgRouteClass.CF_TLS,
                    ),
                ),
            ),
        )
        now = 2_000L
        journal.record(summary(dc = 4))

        val lines = TgJournal.read(dir)
        assertEquals(3, lines.size) // legend + two sessions
        assertTrue("a journal starts with its legend", JSONObject(lines[0]).has("meta"))
        val first = JSONObject(lines[1])
        assertEquals(1_000L, first.getLong("t"))
        assertEquals(2, first.getInt("dc"))
        assertEquals("DIRECT_WS", first.getString("transport"))
        assertEquals(100L, first.getLong("up"))
        assertEquals(200L, first.getLong("down"))
        assertEquals("UPSTREAM_ERROR", first.getString("closed"))
        assertEquals(42L, first.getLong("setup"))
        val attempts = first.getJSONArray("attempts")
        assertEquals(2, attempts.length())
        assertEquals("TLS", attempts.getJSONObject(0).getString("stage"))
        assertFalse(attempts.getJSONObject(0).getBoolean("ok"))
        assertEquals("KWS_MAIN", attempts.getJSONObject(0).getString("route"))
        assertTrue(attempts.getJSONObject(1).getBoolean("ok"))
        for (line in lines) {
            assertFalse("raw error must never reach the journal: $line", "secret" in line || "deadbeef" in line)
        }

        // Bounded: an over-full journal keeps only the newest tail and never loses the last line.
        val smallDir = Files.createTempDirectory("tgjournalsmall").toFile()
        var tick = 0L
        // Real time steps ~1 s per burst-second; the synthetic clock follows the prune interval so the
        // bounded-file contract is exercised under realistic pacing (CZ-24 item 5 rate-limits pruning).
        // CZ-28 grew one session line by `dur`/`net`/`fault` (~40 bytes), so the synthetic cap has to
        // stay above one line: a cap smaller than a single line proves nothing about bounding, it only
        // forces the prune to keep the line that does not fit.
        val small = TgJournal(smallDir, clock = { tick += TgJournal.PRUNE_EVERY_MS; tick }, maxBytes = 900)
        repeat(30) { small.record(summary(dc = it)) }
        val file = File(smallDir, "tg.jsonl")
        assertTrue("journal stays bounded, was ${file.length()}", file.length() <= 900)
        val kept = TgJournal.read(smallDir)
        assertTrue(kept.isNotEmpty())
        assertEquals(29, JSONObject(kept.last()).getInt("dc"))
        assertEquals(tick, JSONObject(kept.last()).getLong("t"))
    }

    /**
     * CT-I07-15.2 (INV15.2): the journal summary over a window counts sessions, failed sessions,
     * volumes and attempts that died at each stage; damaged lines are skipped, old ones excluded.
     */
    @Test
    fun tgSummaryCountsSessionsFailuresAndAttemptStages() {
        val dir = Files.createTempDirectory("tgjournal").toFile()
        var now = 0L
        val journal = TgJournal(dir, clock = { now })
        now = 100L
        journal.record(summary()) // outside the window below
        now = 1_000L
        journal.record(
            summary(
                closedBy = TgSessionCloseCause.UPSTREAM_ERROR, up = 10, down = 20,
                attempts = listOf(
                    TgTransportAttempt(TgTransportKind.DIRECT_WS, false, stage = TgAttemptStage.TLS),
                    TgTransportAttempt(TgTransportKind.CF_WS, false, stage = TgAttemptStage.TLS),
                    TgTransportAttempt(TgTransportKind.CF_WS, true, stage = TgAttemptStage.READY),
                ),
            ),
        )
        now = 2_000L
        journal.record(summary(up = 5, down = 7))
        val lines = TgJournal.read(dir) + "not json at all"

        val summary = TgJournalSummary.of(lines, sinceMs = 1_000L)
        assertEquals(2, summary.sessions)
        assertEquals(0, summary.rejected)
        assertEquals(1, summary.failedSessions)
        assertEquals(mapOf(TgSessionCloseCause.UPSTREAM_ERROR to 1, TgSessionCloseCause.CLIENT_EOF to 1), summary.closeCauses)
        assertEquals(mapOf(TgTransportKind.DIRECT_WS to 2), summary.transportMix)
        assertEquals(15L, summary.up)
        assertEquals(27L, summary.down)
        assertEquals(mapOf(TgAttemptStage.TLS to 2), summary.attemptsByStage)
        assertTrue(TgJournalSummary.of(emptyList(), sinceMs = 0).isEmpty)
    }

    /**
     * R-3: a rejected session says why it died, and a storm of them collapses into one rollup line
     * per second - the file stays readable and the sessions that carried traffic are not evicted.
     */
    @Test
    fun rejectsCarryAClassAndAStormCollapsesIntoOneRollupLinePerSecond() {
        val dir = Files.createTempDirectory("tgstorm").toFile()
        var now = 1_000L
        val journal = TgJournal(dir, clock = { now })

        fun reject(reason: TgRejectReason) = TgSessionSummary(
            dcIdx = null,
            transportKind = null,
            bytesClientToUpstream = 0,
            bytesUpstreamToClient = 0,
            error = "bad init for secret.example with key deadbeef",
            closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
            rejectReason = reason,
        )

        repeat(3) { journal.record(reject(TgRejectReason.BAD_INIT)) }   // second 1: kept verbatim
        now = 2_000L
        repeat(200) { journal.record(reject(TgRejectReason.BAD_INIT)) } // second 2: one rollup line
        // CT-I07-23.2 (INV15 п.4): a non-reject record no longer flushes the bucket (the old behaviour
        // made a quiet second look empty under load); the second boundary flushes it.
        now = 3_000L
        journal.record(summary())                                        // second 2 still collected (CT-I07-23.2)
        journal.flush()                                                  // flush() writes the collected second

        val lines = TgJournal.read(dir)
        val verbatim = lines.filter { it.contains("\"reason\"") }
        assertEquals(3, verbatim.size)
        assertTrue(verbatim.all { JSONObject(it).getString("reason") == "BAD_INIT" })
        val rollup = lines.single { it.contains("\"rollup\"") }
        assertEquals(200, JSONObject(rollup).getInt("rollup"))
        assertEquals(200, JSONObject(rollup).getJSONObject("reasons").getInt("BAD_INIT"))
        assertEquals(2_000L, JSONObject(rollup).getLong("t"))
        assertFalse("the storm must not leak the raw error", lines.any { "deadbeef" in it || "secret.example" in it })

        val counted = TgJournalSummary.of(lines, sinceMs = 0L)
        assertEquals(203, counted.rejected)
        assertEquals(mapOf(TgRejectReason.BAD_INIT to 203), counted.rejectedByReason)
        assertEquals(1, counted.sessions)
        assertTrue("rejects dominate: ${counted.rejectedShare}", counted.rejectedShare > 0.99)

        // A second with a handful of rejects stays verbatim: the file explains small failures.
        val calmDir = Files.createTempDirectory("tgcalm").toFile()
        val calm = TgJournal(calmDir, clock = { 5_000L })
        repeat(5) { calm.record(reject(TgRejectReason.CLOSED_BEFORE_INIT)) }
        calm.flush()
        assertEquals(5, TgJournal.read(calmDir).count { it.contains("\"reason\"") })
    }

    @Test
    fun rollupFlushRecreatesDeletedDirectory() {
        val dir = Files.createTempDirectory("tgrollup").toFile()
        val journal = TgJournal(dir, clock = { 1_000L })
        repeat(6) {
            journal.record(
                summary().copy(
                    dcIdx = null,
                    transportKind = null,
                    closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
                    rejectReason = TgRejectReason.BAD_INIT,
                ),
            )
        }
        // A normal record has already initialized dirCreated. Deleting the directory afterwards
        // must not make the later rollup flush silently lose the bucket.
        journal.record(summary())
        assertTrue(dir.deleteRecursively())

        journal.flush()

        assertTrue(dir.isDirectory)
        val lines = TgJournal.read(dir)
        assertEquals(1, lines.count { JSONObject(it).has("rollup") })
        dir.deleteRecursively()
    }

    /**
     * CT-I07-23.3 (INV16 v2): the config line carries the load state this run started from, so an
     * update that preserved the value (LOADED) is distinguishable from a reinstall that minted
     * anew (CREATED) without asking anybody to believe a comment.
     */
    @Test
    fun theConfigLineCarriesItsLoadState() {
        val dir = Files.createTempDirectory("tgconfigline").toFile()
        val journal = TgJournal(dir, clock = { 1_000L })
        journal.recordConfig(rev = 3, store = "private", port = 1443, persisted = true, state = "LOADED")
        val line = TgJournal.read(dir).single { it.contains("\"config\"") }
        val config = JSONObject(line).getJSONObject("config")
        assertEquals(3, config.getInt("rev"))
        assertEquals("private", config.getString("store"))
        assertEquals("LOADED", config.getString("state"))
        dir.deleteRecursively()
    }

    /**
     * CT-I07-23.11 (INV15 п.4): the reject bucket flushes only at a second boundary (or flush()).
     * A non-reject record inside the same second must not flush it - that flush is what made a
     * quiet second look empty under load in journal (20).
     */
    @Test
    fun rejectBucketFlushesOnlyAtSecondBoundary() {
        val dir = Files.createTempDirectory("tgbucket").toFile()
        var now = 1_000L
        val journal = TgJournal(dir, clock = { now })

        fun reject() = TgSessionSummary(
            dcIdx = null,
            transportKind = null,
            bytesClientToUpstream = 0,
            bytesUpstreamToClient = 0,
            error = "x",
            closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
            rejectReason = TgRejectReason.BAD_INIT,
        )

        journal.record(reject())
        journal.record(reject())
        now = 1_500L
        journal.record(summary())
        assertEquals(
            "still collected inside its second",
            0,
            TgJournal.read(dir).count { it.contains("\"reason\"") },
        )

        now = 2_000L
        journal.record(reject())
        assertEquals(
            "the second boundary flushed the collected second verbatim",
            2,
            TgJournal.read(dir).count { it.contains("\"reason\"") },
        )

        journal.flush()
        assertEquals(3, TgJournal.read(dir).count { it.contains("\"reason\"") })
        dir.deleteRecursively()
    }

    /**
     * CT-I07-23.2 (INV15, A2): identical route decisions are written at most once per
     * [TgJournal.ROUTE_DEC_MIN_MS]; suppressed repeats are counted onto the next line, and a
     * different decision is never suppressed.
     */
    @Test
    fun identicalRouteDecisionsAreCoalescedWithASuppressedCount() {
        val dir = Files.createTempDirectory("tgroutedec").toFile()
        var now = 1_000L
        val journal = TgJournal(dir, clock = { now })
        repeat(100) { journal.recordRouteDecision("proven dead: dc2") }
        var lines = TgJournal.read(dir).filter { it.contains("\"route_dec\"") }
        assertEquals("one line for a hundred identical decisions", 1, lines.size)

        now += TgJournal.ROUTE_DEC_MIN_MS
        journal.recordRouteDecision("proven dead: dc2")          // interval passed: emitted, count attached
        journal.recordRouteDecision("recovered: dc2")            // a different decision: never suppressed
        lines = TgJournal.read(dir).filter { it.contains("\"route_dec\"") }
        assertEquals(3, lines.size)
        assertEquals(99, JSONObject(lines[1]).getInt("route_dec_suppressed"))
        assertFalse(JSONObject(lines[2]).has("route_dec_suppressed"))
    }

    /**
     * CZ-24 (item 5): once the journal is over its cap the prune rereads the whole file. Doing that per
     * rejected socket is O(file) per reject; it is now rate-limited, and the file still comes back
     * under the cap as soon as the interval allows.
     */
    @Test
    fun pruningIsRateLimitedSoAStormDoesNotRereadTheWholeFilePerReject() {
        val stormDir = Files.createTempDirectory("tgprunestorm").toFile()
        val frozen = TgJournal(stormDir, clock = { 10_000L }, maxBytes = 2_000)
        repeat(80) { frozen.record(summary(dc = it)) }
        val stormFile = File(stormDir, "tg.jsonl")
        assertTrue(
            "within one prune interval the file may overshoot the cap: ${stormFile.length()}",
            stormFile.length() > 2_000,
        )

        val calmDir = Files.createTempDirectory("tgprunecalm").toFile()
        var now = 0L
        val calm = TgJournal(calmDir, clock = { now }, maxBytes = 2_000)
        repeat(80) {
            now += TgJournal.PRUNE_EVERY_MS
            calm.record(summary(dc = it))
        }
        val calmFile = File(calmDir, "tg.jsonl")
        assertTrue("pruning still keeps the file bounded: ${calmFile.length()}", calmFile.length() <= 2_000)
        assertEquals(79, JSONObject(TgJournal.read(calmDir).last()).getInt("dc"))
    }

    /**
     * CT-I07-15.3 (INV15.3): the share plan for the picked contour contains only non-empty
     * journals, each under its own file name; "both" never glues or invents a file.
     */
    @Test
    fun sharePlanKeepsOnlyThePickedNonEmptyJournals() {
        val dpi = ConnectionJournal.SHARE_FILE_NAME to "dpi-lines\n"
        val tg = TgJournal.SHARE_FILE_NAME to "tg-lines\n"
        assertEquals(listOf(dpi), JournalSharePlan.plan("dpi-lines\n", "tg-lines\n", JournalSharePlan.Pick.DPI))
        assertEquals(listOf(tg), JournalSharePlan.plan("dpi-lines\n", "tg-lines\n", JournalSharePlan.Pick.TG))
        assertEquals(listOf(dpi, tg), JournalSharePlan.plan("dpi-lines\n", "tg-lines\n", JournalSharePlan.Pick.BOTH))
        assertEquals(listOf(dpi), JournalSharePlan.plan("dpi-lines\n", "", JournalSharePlan.Pick.BOTH))
        assertEquals(listOf(tg), JournalSharePlan.plan("", "tg-lines\n", JournalSharePlan.Pick.BOTH))
        assertEquals(emptyList<Pair<String, String>>(), JournalSharePlan.plan("", "", JournalSharePlan.Pick.BOTH))
        assertEquals(emptyList<Pair<String, String>>(), JournalSharePlan.plan("", "tg-lines\n", JournalSharePlan.Pick.DPI))
    }

    // ---- rc17 (RC14-12): one journal file, one lock, one temp per prune ------------------------

    @Test
    fun twoInstancesOnOneFileNeverInterleaveIntoBrokenRows() {
        val dir = java.nio.file.Files.createTempDirectory("tgjournal-shared").toFile()
        // Small cap + immediate prune: two instances prune while the other appends.
        fun journal() = TgJournal(dir, maxBytes = 2_048L, pruneEveryMs = 0L)
        val first = journal()
        val second = journal()
        val threads = 6
        val perThread = 40
        val workers = (0 until threads).map { t ->
            Thread {
                val j = if (t % 2 == 0) first else second
                repeat(perThread) { n -> j.recordProbe(TgRouteClass.KWS_MAIN, elapsedMs = (t * 100 + n).toLong(), opened = n % 2 == 0) }
            }.apply { start() }
        }
        workers.forEach { it.join(30_000) }

        val lines = TgJournal.read(dir)
        assertTrue("the file must still hold a readable tail", lines.isNotEmpty())
        for (line in lines) {
            // The legend line is a JSON object too; every kept row must parse either way.
            assertTrue(
                "a row written under a shared lock must never be torn by another instance's prune: $line",
                runCatching { org.json.JSONObject(line) }.isSuccess,
            )
        }
        val leftovers = dir.listFiles().orEmpty().filter { it.name.contains(".tmp") }
        assertTrue("a prune's temp file must not survive it: $leftovers", leftovers.isEmpty())
    }

    @Test
    fun everyInstanceUsesTheSameLockForTheSameFile() {
        val dir = java.nio.file.Files.createTempDirectory("tgjournal-lock").toFile()
        TgJournal(dir)
        TgJournal(dir)
        // Two journals of one directory must share the file's lock: appending through each of them
        // must never run concurrently with the other's prune.
        val lockA = TgJournal.lockFor(java.io.File(dir, TgJournal.FILE_NAME))
        val lockB = TgJournal.lockFor(java.io.File(dir.canonicalFile, TgJournal.FILE_NAME))
        assertTrue("one file, one lock", lockA === lockB)
        assertTrue("a second instance must not get its own lock", lockA === lockB)

    }
}
