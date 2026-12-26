package io.github.firstagentdev.byezapret

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal fun Context.tgJournalDirectory() = File(noBackupFilesDir, TgJournal.DIRECTORY)

/**
 * CT-I07-15.1 (INV15.1) + R-3: the TG contour's own on-disk journal - one JSON line per finished
 * relay session, plus what the line alone cannot explain.
 *
 * Three line kinds, all shape-only (enum names and numbers): the raw error text, domains and secrets
 * never reach the file (INV3), so it is safe to share as-is.
 *  - `{"meta":…}` first line: the legend (journal name, version, field list), so a reader - human or
 *    agent - never has to guess what `closed` or `reason` mean.
 *  - a session line per finished session, with `reason` when the session never reached upstream.
 *  - `{"t":…,"rollup":N,"reasons":{…}}` instead of hundreds of individual rejects in one second: a
 *    storm must not evict the sessions that actually carried traffic, nor make the file unreadable.
 *
 * Up to [KEEP_REJECT_LINES] rejects per second are kept verbatim; past that the second collapses into
 * one rollup line. A write failure is swallowed - the journal must never break the relay. The file is
 * pruned to its newest tail once over [maxBytes], and the legend is re-added after pruning.
 */
class TgJournal(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxBytes: Long = MAX_FILE_BYTES,
    /** Pruning rereads the whole file; a storm must not pay that per rejected socket. */
    private val pruneEveryMs: Long = PRUNE_EVERY_MS,
    /** CZ-28: which network a session ran on - the confound that made the 2026-12-26 wall ambiguous. */
    private val networkLabel: () -> String? = { null },
    /**
     * CZ-28: the owner's checkbox. Off by default; it changes verbosity only, never which facts the file
     * records (see [lineOf] and [KEEP_REJECT_LINES_EXTENDED]).
     */
    private val extended: Boolean = false,
) {
    private val lock = Any()
    private var lastPruneMs: Long? = null

    /** Rejects of the second being collected; flushed when the second changes or a session lands. */
    private val bucket = ArrayList<String>()
    private val bucketReasons = HashMap<TgRejectReason, Int>()
    private var bucketSec = 0L
    /** CZ-32: a run closes once. Two stop sites wrote two identical markers with the wrong gen. */
    private var stopRecorded = false
    private var runGeneration: Int? = null
    private var bucketCount = 0

    fun record(summary: TgSessionSummary) {
        val now = clock()
        synchronized(lock) {
            runCatching {
                directory.mkdirs()
                val reason = summary.rejectReason
                if (reason == null) {
                    flushBucketLocked()
                    appendLocked(lineOf(summary, now, networkLabel(), extended))
                } else {
                    bucketLocked(now / 1000, reason, lineOf(summary, now, networkLabel(), extended))
                }
                pruneIfDueLocked(now)
            }
        }
    }

    /**
     * CZ-25: one measured dial - written when a dial cut by our own budget was allowed to finish anyway,
     * so the release comparison answers "is 2.5 s too tight on LTE?" with numbers instead of opinions.
     * Shape-only: a route class, a duration and a boolean.
     */
    fun recordProbe(route: TgRouteClass?, elapsedMs: Long, opened: Boolean) {
        val json = JSONObject()
            .put("t", clock())
            .put("probe", PROBE_WS_OPEN)
            .put("ms", elapsedMs)
            .put("ok", opened)
        route?.let { json.put("route", it.name) }
        synchronized(lock) {
            runCatching {
                directory.mkdirs()
                appendLocked(json.toString())
            }
        }
    }

    /**
     * CZ-28: a run marker. Until now the file could not answer "was the relay restarted between these
     * two lines?", which is the difference between "the 5-minute cooldown failed" and "its state was
     * recreated" - both plausible, and unprovable from the journal.
     */
    fun recordRun(event: String, generation: Int) {
        synchronized(lock) {
            if (event == "stop") {
                if (stopRecorded) return
                stopRecorded = true
            } else {
                stopRecorded = false
                runGeneration = generation
            }
            // A stop marker reports the run it closes; gen_now keeps a real increment visible.
            val gen = if (event == "stop") (runGeneration ?: generation) else generation
            val json = JSONObject()
                .put("t", clock())
                .put("run", event)
                .put("gen", gen)
                .put("ext", extended)
            if (event == "stop" && gen != generation) json.put("gen_now", generation)
            networkLabel()?.let { json.put("net", it) }
            append(json.toString())
        }
    }

    /**
     * CZ-33: an in-app probe of `/api` (TLS and plain, POST and HEAD) as one line, so the owner can
     * answer "does the edge answer POST at all, and how fast is the first byte" without a PC or root.
     * [probes] is a pre-built JSON array; the journal never parses it.
     */
    fun recordNetCheck(domain: String, probes: String) {
        append(
            JSONObject()
                .put("t", clock())
                .put("netcheck", JSONObject().put("domain", domain).put("probes", org.json.JSONArray(probes)))
                .toString(),
        )
    }

    /** CZ-28: a route decision ("proven dead", "skipped", "recovered") as a line, not only logcat. */
    fun recordRouteDecision(line: String) {
        append(JSONObject().put("t", clock()).put("route_dec", line).toString())
    }

    /** Writes out the rejects still being collected; safe on a shutdown path, never throws. */
    fun flush() {
        synchronized(lock) {
            runCatching { flushBucketLocked() }
        }
    }

    private fun append(line: String) {
        synchronized(lock) {
            runCatching {
                directory.mkdirs()
                appendLocked(line)
            }
        }
    }

    private fun bucketLocked(sec: Long, reason: TgRejectReason, line: String) {
        if (bucketCount > 0 && sec != bucketSec) flushBucketLocked()
        bucketSec = sec
        bucketCount++
        bucketReasons[reason] = (bucketReasons[reason] ?: 0) + 1
        if (bucketCount <= keepRejectLines) bucket += line
    }

    private val keepRejectLines: Int
        get() = if (extended) KEEP_REJECT_LINES_EXTENDED else KEEP_REJECT_LINES

    private fun flushBucketLocked() {
        if (bucketCount == 0) return
        if (bucketCount <= keepRejectLines) {
            bucket.forEach(::appendLocked)
        } else {
            appendLocked(rollupOf(bucketSec, bucketCount, bucketReasons))
        }
        bucket.clear()
        bucketReasons.clear()
        bucketCount = 0
    }

    private fun appendLocked(line: String) {
        val file = File(directory, FILE)
        val needsLegend = !file.isFile || file.length() == 0L
        file.appendText((if (needsLegend) "$META_LINE\n" else "") + line + "\n")
    }

    /**
     * CZ-24 (item 5): the over-cap prune is O(file). At 664 rejects/s it would reread 4 MB per socket,
     * so it runs at most once per [pruneEveryMs]; between runs the file may overshoot the cap by what
     * one interval of traffic weighs (tens of KB), which the next prune takes back.
     */
    private fun pruneIfDueLocked(now: Long) {
        val file = File(directory, FILE)
        if (!file.isFile || file.length() <= maxBytes) return
        val last = lastPruneMs
        if (last != null && now - last < pruneEveryMs) return
        lastPruneMs = now
        pruneLocked()
    }

    private fun pruneLocked() {
        val file = File(directory, FILE)
        if (!file.isFile || file.length() <= maxBytes) return
        val kept = ArrayList<String>()
        var keptBytes = 0L
        for (line in file.readLines().asReversed()) {
            if (isMetaLine(line)) continue
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (keptBytes + bytes > maxBytes / 2 && kept.isNotEmpty()) break
            kept += line
            keptBytes += bytes
        }
        val next = File(file.path + ".tmp")
        runCatching {
            next.writeText(META_LINE + "\n" + kept.asReversed().joinToString("\n", postfix = "\n"))
            if (!next.renameTo(file)) next.delete()
        }
    }

    companion object {
        const val DIRECTORY = "tg-journal"
        const val SHARE_FILE_NAME = "tg-journal.txt"

        /** A day of TG sessions is nowhere near this; the cap is a safety bound, not a budget. */
        const val MAX_FILE_BYTES = 4L * 1024 * 1024

        /** Rejects kept verbatim per second; the rest of the second becomes one rollup line. */
        const val KEEP_REJECT_LINES = 5

        /** Extended diagnostics keeps more of a storm verbatim; the rollup still bounds the file. */
        const val KEEP_REJECT_LINES_EXTENDED = 50

        /** How often the over-cap prune may reread the file (see [pruneIfDueLocked]). */
        const val PRUNE_EVERY_MS = 1_000L

        /** Probe kind for a WebSocket dial measured past our own budget. */
        const val PROBE_WS_OPEN = "ws_open"

        private const val FILE = "tg.jsonl"

        /** The legend every journal file starts with; readers skip it, agents use it. */
        val META_LINE: String = JSONObject()
            .put(
                "meta",
                JSONObject()
                    .put("journal", "tg")
                    .put("v", 1)
                    .put(
                        "fields",
                        "t=ms,dc,transport,up,down,closed,reason,setup,dur,fault,net,attempts[];" + "run: relay start/stop with gen and net;route_dec: route decision text;netcheck: in-app /api probe (scheme,method,status,ttfb);" +
                            "reason: CLOSED_BEFORE_INIT|BAD_INIT|TLS_HELLO|HTTP_CLIENT|INIT_TIMEOUT|OTHER;" +
                            "rollup: rollup=count of rejects in that second, reasons=map;" +
                            "probe: one measured dial (ms, ok, route) - not a session",
                    ),
            )
            .toString()

        internal fun isMetaLine(line: String): Boolean =
            runCatching { JSONObject(line).has("meta") }.getOrDefault(false)

        /** All lines, oldest first. Empty when nothing was ever recorded. */
        fun read(directory: File): List<String> =
            runCatching { File(directory, FILE).readLines() }.getOrDefault(emptyList())

        fun clear(directory: File): Boolean {
            val file = File(directory, FILE)
            return !file.exists() || file.delete()
        }

        internal fun lineOf(
            summary: TgSessionSummary,
            atMs: Long,
            network: String? = null,
            extended: Boolean = false,
        ): String {
            val json = JSONObject().put("t", atMs)
            summary.dcIdx?.let { json.put("dc", it) }
            summary.transportKind?.let { json.put("transport", it.name) }
            summary.rejectReason?.let { json.put("reason", it.name) }
            json.put("up", summary.bytesClientToUpstream)
                .put("down", summary.bytesUpstreamToClient)
                .put("closed", summary.closedBy.name)
                .put("setup", summary.setupMs)
                .put("dur", summary.durationMs)
            // CZ-28: the class of the upstream failure, not just "UPSTREAM_ERROR" for everything.
            // CZ-32: a rejected socket never reached a transport, so it has no transport fault. The
            // rc6 run proved the confusion: 5 HANDSHAKE_REJECTED lines carried fault=RESET because the
            // classifier matched the word "closed" in "Client closed before 64-byte obf2 init".
            // CZ-35: `fault` answers "what did the transport break on". When the client is the one who
            // left first, there is nothing to classify - and a number that calls a finished download a
            // "RESET" is exactly what sent §19 of the register after the wrong suspect.
            val faultBearing = summary.closedBy == TgSessionCloseCause.UPSTREAM_ERROR ||
                summary.closedBy == TgSessionCloseCause.UPSTREAM_EOF ||
                summary.closedBy == TgSessionCloseCause.LOCAL_ERROR ||
                summary.closedBy == TgSessionCloseCause.LOCAL_CAPACITY
            if (summary.rejectReason == null && faultBearing) {
                TgSessionFault.classify(summary.error)?.let { json.put("fault", it.name) }
            }
            network?.let { json.put("net", it) }
            if (extended) {
                // Verbose, still shape-only: the error text is produced by our own code and censored
                // before it reaches here. Bounded so a pathological text cannot bloat the file.
                summary.error?.let { json.put("err", it.take(160)) }
            }
            val attempts = JSONArray()
            summary.attempts.forEach { attempt ->
                val one = JSONObject()
                    .put("kind", attempt.kind.name)
                    .put("ok", attempt.succeeded)
                    .put("ms", attempt.elapsedMs)
                    .put("stage", attempt.stage.name)
                attempt.route?.let { one.put("route", it.name) }
                attempts.put(one)
            }
            json.put("attempts", attempts)
            return json.toString()
        }

        internal fun rollupOf(atSec: Long, count: Int, reasons: Map<TgRejectReason, Int>): String {
            val byReason = JSONObject()
            reasons.forEach { (reason, n) -> byReason.put(reason.name, n) }
            return JSONObject()
                .put("t", atSec * 1000)
                .put("rollup", count)
                .put("reasons", byReason)
                .toString()
        }
    }
}

/**
 * CT-I07-15.2 (INV15.2) + R-3: what the diagnostics screen can say about the TG contour over a window.
 *
 * R-3 was the reason this stopped being "sessions and failures": with 39 317 rejects and 5 real
 * sessions in three minutes the screen said "17 failed" and called the other 39 300 healthy. Rejects
 * are now counted where they happen, with their class, and rolled-up rejects are counted too, so the
 * numbers on the screen and in the file agree. Damaged lines are skipped.
 */
internal data class TgJournalSummary(
    val sessions: Int,
    val rejected: Int,
    val failedSessions: Int,
    val up: Long,
    val down: Long,
    val attemptsByStage: Map<TgAttemptStage, Int>,
    val rejectedByReason: Map<TgRejectReason, Int> = emptyMap(),
    val closeCauses: Map<TgSessionCloseCause, Int> = emptyMap(),
    val transportMix: Map<TgTransportKind, Int> = emptyMap(),
    /** Sessions on a media DC (Telegram uses the negative index for the media endpoint). */
    val mediaDcSessions: Int = 0,
    val setupMaxMs: Long = 0L,
    val setupOverBudget: Int = 0,
) {
    val isEmpty: Boolean get() = sessions == 0 && rejected == 0

    /** Rejects as a share of everything that touched the contour, for the one-line verdict. */
    val rejectedShare: Double
        get() = when (val total = sessions + rejected) {
            0 -> 0.0
            else -> rejected.toDouble() / total
        }

    companion object {
        /**
         * Setup longer than this means Telegram already looks broken to the owner: three upstream
         * dial timeouts of the chain (8-10 s each) plus a 5 s margin. Measured on the owner's journal:
         * the worst real setup was 38.1 s, so the budget flags exactly those sessions.
         */
        /**
         * INV-TG-SETUP-1: the invariant is 12 s. It used to be 35 s - a value chosen when nobody had
         * measured, and one that hid exactly the pathology it was meant to catch (rc6 H2 sessions with
         * `setup` 4-8 s while media starved). A session that needs more than 12 s to get going is
         * already "Telegram that does not work", and the counter must say so.
         */
        const val SETUP_BUDGET_MS: Long = 12_000L

        fun of(lines: List<String>, sinceMs: Long): TgJournalSummary {
            var sessions = 0
            var rejected = 0
            var failed = 0
            var up = 0L
            var down = 0L
            var mediaDc = 0
            var setupMax = 0L
            var setupOver = 0
            val byStage = HashMap<TgAttemptStage, Int>()
            val byReason = HashMap<TgRejectReason, Int>()
            val byClose = HashMap<TgSessionCloseCause, Int>()
            val byTransport = HashMap<TgTransportKind, Int>()
            for (line in lines) {
                val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                if (json.has("meta") || json.has("probe") || json.has("run") || json.has("route_dec") ||
                    json.has("netcheck")
                ) {
                    continue
                }
                if (json.optLong("t", 0L) < sinceMs) continue
                val rolled = json.optInt("rollup", 0)
                if (rolled > 0) {
                    rejected += rolled
                    val reasons = json.optJSONObject("reasons")
                    if (reasons != null) {
                        for (key in reasons.keys()) {
                            val reason = rejectReasonOf(key) ?: continue
                            byReason[reason] = (byReason[reason] ?: 0) + reasons.optInt(key, 0)
                        }
                    }
                    continue
                }
                val reason = json.optString("reason", "").takeIf { it.isNotEmpty() }?.let(::rejectReasonOf)
                if (reason != null) {
                    rejected++
                    byReason[reason] = (byReason[reason] ?: 0) + 1
                    continue
                }
                sessions++
                if (json.optString("closed") == TgSessionCloseCause.UPSTREAM_ERROR.name) failed++
                up += json.optLong("up", 0L)
                down += json.optLong("down", 0L)
                closeCauseOf(json.optString("closed", ""))?.let { byClose[it] = (byClose[it] ?: 0) + 1 }
                transportOf(json.optString("transport", ""))?.let { byTransport[it] = (byTransport[it] ?: 0) + 1 }
                if (json.optInt("dc", 0) < 0) mediaDc++
                val setup = json.optLong("setup", 0L)
                if (setup > setupMax) setupMax = setup
                if (setup > SETUP_BUDGET_MS) setupOver++
                val attempts = json.optJSONArray("attempts") ?: continue
                for (at in 0 until attempts.length()) {
                    val attempt = attempts.optJSONObject(at) ?: continue
                    if (attempt.optBoolean("ok", true)) continue
                    val stage = TgAttemptStage.entries.firstOrNull { it.name == attempt.optString("stage") } ?: continue
                    byStage[stage] = (byStage[stage] ?: 0) + 1
                }
            }
            return TgJournalSummary(
                sessions = sessions,
                rejected = rejected,
                failedSessions = failed,
                up = up,
                down = down,
                attemptsByStage = byStage,
                rejectedByReason = byReason,
                closeCauses = byClose,
                transportMix = byTransport,
                mediaDcSessions = mediaDc,
                setupMaxMs = setupMax,
                setupOverBudget = setupOver,
            )
        }

        private fun rejectReasonOf(name: String): TgRejectReason? =
            TgRejectReason.entries.firstOrNull { it.name == name }

        private fun closeCauseOf(name: String): TgSessionCloseCause? =
            TgSessionCloseCause.entries.firstOrNull { it.name == name }

        private fun transportOf(name: String): TgTransportKind? =
            TgTransportKind.entries.firstOrNull { it.name == name }
    }
}

/**
 * CT-I07-15.3 (INV15.3): which journal files a share sends for the picked contour - only the
 * non-empty ones, each under its own name. The caller toasts for the pick when the plan is empty.
 */
internal object JournalSharePlan {
    enum class Pick { DPI, TG, BOTH }

    fun plan(dpiText: String, tgText: String, pick: Pick): List<Pair<String, String>> {
        val dpi = ConnectionJournal.SHARE_FILE_NAME to dpiText
        val tg = TgJournal.SHARE_FILE_NAME to tgText
        val wanted = when (pick) {
            Pick.DPI -> listOf(dpi)
            Pick.TG -> listOf(tg)
            Pick.BOTH -> listOf(dpi, tg)
        }
        return wanted.filter { it.second.isNotBlank() }
    }
}
