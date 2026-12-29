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
 * Shape-only by construction (enum names, numbers, fingerprints): session error texts, domains and
 * secrets never reach the file (INV3), so it is safe to share as-is. Two deliberate exceptions are
 * themselves shape-only: a refused socket's `why` (a code from a fixed vocabulary, never client data) and
 * a `/api` probe's 8-hex domain fingerprint instead of the domain.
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
    /**
     * rc17 (RC14-12): one lock **per journal file**, shared by every instance in the process.
     *
     * The service, the diagnostics screen and the application's trim each build their own [TgJournal];
     * with a per-instance lock they could rename a pruned file over lines another instance had just
     * appended, and the shared `tg.jsonl.tmp` name let two pruners write into the same temp file at once.
     * The file is the resource; the lock belongs to the file, not to the object.
     */
    private val lock: Any = lockFor(File(directory, FILE_NAME))
    private var lastPruneMs: Long? = null

    /**
     * CT-I07-23.2 (INV15 п.4): rejects of the second being collected. Flushed only on a second
     * boundary or flush(). Lines are materialized as JSON only for the first
     * [KEEP_REJECT_LINES] of the second; beyond that the bucket keeps counters only.
     */
    private val bucket = ArrayList<TgSessionSummary>()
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
                val reason = summary.rejectReason
                if (reason == null) {
                    ensureDirLocked()
                    appendLocked(lineOf(summary, now, networkLabel(), extended))
                } else {
                    bucketLocked(now / 1000, reason, summary)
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
                ensureDirLocked()
                appendLocked(json.toString())
            }
        }
    }

    /**
     * CZ-28: a run marker. Until now the file could not answer "was the relay restarted between these
     * two lines?", which is the difference between "the 5-minute cooldown failed" and "its state was
     * recreated" - both plausible, and unprovable from the journal.
     */
    fun recordRun(event: String, generation: Int): Long? {
        synchronized(lock) {
            if (event == "stop") {
                if (stopRecorded) return null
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
            // F-rc10-1: the previous run of *this file* ended without its stop marker - the process was
            // killed or crashed, not stopped. Without this flag a reader cannot tell the two apart, and
            // the 2026-12-27 test showed three such runs with no trace of why.
            // F-rc11-3: the call also returns the start of the run it found open, so the caller can ask
            // the platform (ActivityManager exit reasons) why that process ended - the one fact this file
            // cannot carry on its own.
            val previousStartMs = if (event == "start") previousUncleanStartMsLocked() else null
            if (previousStartMs != null) json.put("prev_unclean", true)
            networkLabel()?.let { json.put("net", it) }
            append(json.toString())
            return previousStartMs
        }
    }

    /**
     * F-rc10-1: was the last run in this file left open, and when did it start? A missing file, a
     * legend-only file, a trailing `stop` and a trailing `died` (L1) all mean "no". The timestamp is 0
     * when the line carried none - the caller then asks the platform without a lower bound.
     */
    private fun previousUncleanStartMsLocked(): Long? {
        val file = File(directory, FILE_NAME)
        if (!file.isFile) return null
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        for (line in lines.asReversed()) {
            if (isMetaLine(line)) continue
            val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
            val run = json.optString("run")
            if (run.isEmpty()) continue
            // rc13: `beat` is a sign of *life*, not a closing marker. Counting it as "the last run
            // line" made every run that lived past its first beat look cleanly closed - so
            // `prev_unclean` never fired for a real death, and the owner's 2026-12-27 journals show
            // three process deaths followed by a `start` with no marker at all. Only the markers that
            // close or open a run are evidence here.
            if (run == BEAT) continue
            return if (run == RUN_START) json.optLong("t", 0L) else null
        }
        return null
    }

    /**
     * L1 (round-2 review): the accept loop can end on its own - a bind that later fails, `EMFILE` after a
     * storm, a socket error the loop does not retry. The run is then over, and the file must say so: a
     * `died` line names the cause and, unlike a missing stop marker, does NOT make the next start look
     * like a dead process.
     */
    fun recordRunDied(cause: String, generation: Int) {
        synchronized(lock) { stopRecorded = true }
        append(
            JSONObject()
                .put("t", clock())
                .put("run", RUN_DIED)
                .put("gen", generation)
                .put("why", cause)
                .toString(),
        )
    }

    /**
     * F-rc11-3 (round-2 review): why the *previous* process ended, from the platform's own exit reasons.
     * Written right after a `start` that carried `prev_unclean`, so a silent death stops being a guess
     * between "the system killed us" and "we crashed natively".
     */
    internal fun recordProcessExit(record: TgProcessExitRecord?) {
        val payload = JSONObject()
        if (record == null) {
            payload.put("reason", "NOT_REPORTED")
        } else {
            payload.put("reason", TgProcessExit.reasonName(record.reason))
            payload.put("ts", record.timestampMs)
            record.processName?.let { payload.put("proc", it) }
            payload.put("imp", record.importance)
            record.description?.take(120)?.let { payload.put("desc", it) }
        }
        append(JSONObject().put("t", clock()).put("exit", payload).toString())
    }

    /** L3 (round-2 review): the prune is O(file) and belongs off the stop path. */
    private fun onMainThread(): Boolean = runCatching {
        android.os.Looper.myLooper() != null && android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
    }.getOrDefault(false)

    /**
     * CZ-33 (as corrected by the rc2..rc10 review, F1): an in-app probe of `/api` (TLS and plain, POST
     * and HEAD) as one line, so the owner can answer "does the edge answer POST at all, and how fast is
     * the first byte" without a PC or root.
     *
     * The domain itself is **never written**: the journal leaves the device through a share sheet, and
     * a front domain in a shared file is exactly what INV3 exists to prevent. The line carries the
     * probe's position in the list ([index]) and an 8-hex fingerprint ([fingerprint]) - enough to match
     * two runs or two lines, not enough to learn the address. Probe error texts are censored against
     * the very domain and secret they may quote (DNS failures name the host).
     *
     * F3: the whole body is wrapped, so a malformed [probes] payload cannot throw at the caller - the
     * journal's contract is that it never breaks the relay or the diagnostics screen.
     */
    fun recordNetCheck(index: Int, domain: String, probes: String) {
        runCatching {
            val safeProbes = runCatching {
                val array = JSONArray(probes)
                for (i in 0 until array.length()) {
                    val one = array.optJSONObject(i) ?: continue
                    val raw = one.optString("err", "")
                    if (raw.isEmpty()) continue
                    one.put(
                        "err",
                        TgLogCensor.censor(raw, sensitiveDomains = listOf(domain)).take(120),
                    )
                }
                array
            }.getOrElse { JSONArray() }
            append(
                JSONObject()
                    .put("t", clock())
                    .put(
                        "netcheck",
                        JSONObject()
                            .put("idx", index)
                            .put("fp", fingerprint(domain))
                            .put("probes", safeProbes),
                    )
                    .toString(),
            )
        }
    }

    /** Eight hex characters of the domain's hash: stable across runs, useless as an address. */
    internal fun fingerprint(domain: String): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(domain.trim().lowercase().toByteArray(Charsets.UTF_8))
        return digest.take(4).joinToString("") { "%02x".format(it) }
    }

    /**
     * F-rc10-1: "the app was alive at t". One line every [BEAT_EVERY_MS] answers the question the
     * 2026-12-27 journal could not: *when* the process stopped existing, and whether its main thread
     * was frozen ([mainStallMs]) shortly before that. [heapMb] is the live heap, the size an OOM kill
     * would show.
     */
    fun recordBeat(generation: Int, mainStallMs: Long, heapMb: Long, sleepMs: Long = 0L) {
        append(
            JSONObject()
                .put("t", clock())
                .put("run", BEAT)
                .put("gen", generation)
                // F-rc11-1/F-rc11-4: ticks the main thread MISSED, not the time since its last tick - the
                // old form read ~5000 ms on a perfectly healthy process and hid real stalls among them.
                .put("main_stall_ms", mainStallMs)
                // F-rc11-4: the field journal could not separate "our main thread froze" from "the device
                // slept"; deep sleep delays every timer, and only this number tells them apart.
                .put("sleep_ms", sleepMs)
                .put("heap_mb", heapMb)
                .toString(),
        )
    }

    /**
     * F-rc10-1: a live process was told by the platform that memory is tight. Trim levels climbing
     * before a silent death are the difference between "our thread threw" and "the system took us out".
     */
    fun recordTrim(level: Int) {
        append(JSONObject().put("t", clock()).put("trim", level).toString())
    }

    /**
     * rc15: what this run is actually running with - the storage kind, the revision and the port. Shape
     * only, never a secret. The cross-audit of 2026-12-27 was right that "the secret survives a
     * reinstall" was a claim with no evidence attached; this line is the evidence. `store:"anchor"` plus
     * a revision that did not reset across an uninstall means the old value was reused; `store:"local"`
     * means this device has no anchor and durability does not apply.
     */
    fun recordConfig(rev: Int, store: String, port: Int, persisted: Boolean = true, state: String? = null) {
        // CT-I07-23.3 (INV16 v2): `state` is the load outcome this run started from (LOADED/CREATED/
        // CORRUPT/...) - the evidence that an update preserved the value or a reinstall minted anew.
        val config = JSONObject()
            .put("rev", rev)
            .put("store", store)
            .put("port", port)
            .put("persisted", persisted)
        if (state != null) config.put("state", state)
        append(
            JSONObject()
                .put("t", clock())
                .put("config", config)
                .toString(),
        )
    }

    /** CZ-28: a route decision ("proven dead", "skipped", "recovered") as a line, not only logcat. */
    private var lastRouteDecKey: String? = null
    private var lastRouteDecMs = Long.MIN_VALUE
    private var suppressedRouteDec = 0

    /**
     * CT-I07-23.2 (INV15, A2): route decisions were written verbatim per dial - in a storm that is
     * thousands of identical lines (8862 in 62 s in journal (20)). The same decision is written at
     * most once per [ROUTE_DEC_MIN_MS]; suppressed repeats are counted and the count is attached to
     * the next emitted line, so no fact is lost, only the repetition. Rate-limited under the journal
     * lock (this method is the whole throttle; [append] is called only for emitted lines).
     */
    fun recordRouteDecision(line: String) {
        val now = clock()
        synchronized(lock) {
            if (line == lastRouteDecKey && now - lastRouteDecMs < ROUTE_DEC_MIN_MS) {
                suppressedRouteDec++
                return
            }
            val json = JSONObject().put("t", now).put("route_dec", line)
            if (suppressedRouteDec > 0) {
                json.put("route_dec_suppressed", suppressedRouteDec)
                suppressedRouteDec = 0
            }
            lastRouteDecKey = line
            lastRouteDecMs = now
            appendLockedLine(json.toString(), now)
        }
    }

    /** Emits one already-built line under the journal lock, creating the directory once (CT-I07-23.2). */
    private fun appendLockedLine(line: String, now: Long) {
        runCatching {
            ensureDirLocked()
            appendLocked(line)
            if (!onMainThread()) pruneIfDueLocked(now)
        }
    }

    /** CT-I07-23.2 (INV15 п.4): the directory is created once per journal instance, not per record. */
    private var dirCreated = false

    private fun ensureDirLocked() {
        // mkdirs() is avoided on the hot path, but dirCreated alone is not proof: an external
        // cleaner (or a restored app-data directory) can remove the app-specific directory while
        // this journal instance is alive. Recreate it before every write that needs it.
        if (dirCreated && directory.isDirectory) return
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            throw java.io.IOException("tg journal: cannot create ${directory.path}")
        }
        dirCreated = true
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
                ensureDirLocked()
                appendLocked(line)
                // H1 (rc2..rc10 review): the cap was enforced only from record(), so a run that wrote
                // nothing but route/marker lines could pass MAX_FILE_BYTES and stay there. The prune is
                // rate-limited by PRUNE_EVERY_MS, so paying it from every writer costs nothing.
                // L3 (round-2 review): except on the main thread, where it lands on the stop path
                // (stopRelay/onDestroy/onTrimMemory) and rereads the whole file. Sessions, beats, probes
                // and route decisions are written from background threads and prune as before.
                if (!onMainThread()) pruneIfDueLocked(clock())
            }
        }
    }

    private fun bucketLocked(sec: Long, reason: TgRejectReason, summary: TgSessionSummary) {
        if (bucketCount > 0 && sec != bucketSec) flushBucketLocked()
        bucketSec = sec
        bucketCount++
        bucketReasons[reason] = (bucketReasons[reason] ?: 0) + 1
        // CT-I07-23.2 (INV15 п.4): JSON is built only for the lines that will be kept; lines beyond
        // the cap influence nothing but the counters, so they never pay for JSONObject.
        if (bucketCount <= keepRejectLines) bucket += summary
    }

    private val keepRejectLines: Int
        get() = if (extended) KEEP_REJECT_LINES_EXTENDED else KEEP_REJECT_LINES

    private fun flushBucketLocked() {
        if (bucketCount == 0) return
        // Both verbatim and rollup flushes must recreate the app-specific directory after an
        // external cleanup; otherwise a rollup is silently dropped and its counters are lost.
        ensureDirLocked()
        if (bucketCount <= keepRejectLines) {
            val atMs = bucketSec * 1000
            bucket.forEach { appendLocked(lineOf(it, atMs, networkLabel(), extended)) }
        } else {
            appendLocked(rollupOf(bucketSec, bucketCount, bucketReasons))
        }
        bucket.clear()
        bucketReasons.clear()
        bucketCount = 0
    }

    private fun appendLocked(line: String) {
        val file = File(directory, FILE_NAME)
        val needsLegend = !file.isFile || file.length() == 0L
        file.appendText((if (needsLegend) "$META_LINE\n" else "") + line + "\n")
    }

    /**
     * CZ-24 (item 5): the over-cap prune is O(file). At 664 rejects/s it would reread 4 MB per socket,
     * so it runs at most once per [pruneEveryMs]; between runs the file may overshoot the cap by what
     * one interval of traffic weighs (tens of KB), which the next prune takes back.
     */
    private fun pruneIfDueLocked(now: Long) {
        val file = File(directory, FILE_NAME)
        if (!file.isFile || file.length() <= maxBytes) return
        val last = lastPruneMs
        if (last != null && now - last < pruneEveryMs) return
        lastPruneMs = now
        pruneLocked()
    }

    private fun pruneLocked() {
        val file = File(directory, FILE_NAME)
        if (!file.isFile || file.length() <= maxBytes) return
        // The legend is rewritten together with the kept tail, so it comes out of the same budget: a
        // legend that grew (rc12) must not be able to push the file past its own cap. Caught by the
        // scaled-down cap in TgJournalTest, where the legend is a real fraction of the limit.
        val legendBytes = META_LINE.toByteArray(Charsets.UTF_8).size + 1L
        val budget = minOf(maxBytes / 2, (maxBytes - legendBytes - 1L).coerceAtLeast(0L))
        val kept = ArrayList<String>()
        var keptBytes = 0L
        for (line in file.readLines().asReversed()) {
            if (isMetaLine(line)) continue
            val bytes = line.toByteArray(Charsets.UTF_8).size + 1L
            if (keptBytes + bytes > budget && kept.isNotEmpty()) break
            kept += line
            keptBytes += bytes
        }
        // rc17 (RC14-12): a unique temp per prune. Two pruners can overlap even with the shared lock when
        // a crash writer is in flight; a shared `.tmp` let one overwrite the other's half-written file and
        // then rename it into place.
        val next = File(file.path + TEMP_SUFFIX + processTag + "." + pruneCounter.incrementAndGet())
        runCatching {
            next.writeText(META_LINE + "\n" + kept.asReversed().joinToString("\n", postfix = "\n"))
            if (!next.renameTo(file)) next.delete()
        }
    }

    companion object {
        /** rc17 (RC14-12): prefix of a prune's temporary file - unique per process and per prune. */
        private const val TEMP_SUFFIX = ".tmp."

        private val processTag: String = java.util.UUID.randomUUID().toString().substring(0, 8)
        private val pruneCounter = java.util.concurrent.atomic.AtomicLong(0L)

        /** One lock per canonical journal path, so two instances cannot interleave against one file. */
        private val fileLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        internal fun lockFor(file: File): Any =
            fileLocks.computeIfAbsent(runCatching { file.canonicalPath }.getOrDefault(file.path)) { Any() }

        const val DIRECTORY = "tg-journal"
        const val SHARE_FILE_NAME = "tg-journal.txt"

        /** A day of TG sessions is nowhere near this; the cap is a safety bound, not a budget. */
        const val MAX_FILE_BYTES = 4L * 1024 * 1024

        /** Rejects kept verbatim per second; the rest of the second becomes one rollup line. */
        /** CT-I07-23.2 (INV15, A2): identical route decisions repeat at most this often in the journal. */
        const val ROUTE_DEC_MIN_MS = 10_000L

        const val KEEP_REJECT_LINES = 5

        /** Extended diagnostics keeps more of a storm verbatim; the rollup still bounds the file. */
        const val KEEP_REJECT_LINES_EXTENDED = 50

        /** How often the over-cap prune may reread the file (see [pruneIfDueLocked]). */
        const val PRUNE_EVERY_MS = 1_000L

        /** Probe kind for a WebSocket dial measured past our own budget. */
        const val PROBE_WS_OPEN = "ws_open"

        /** F-rc10-1: the liveness marker's `run` value - it is not a start or a stop. */
        const val BEAT = "beat"

        /** L1: the run ended without a stop request - the listener died, the process did not. */
        const val RUN_DIED = "died"

        const val RUN_START = "start"

        /** F-rc10-1: one beat every half minute is 120 lines an hour, and pins a death to +/-30 s. */
        const val BEAT_EVERY_MS = 30_000L



        /** The journal's file name; [TgCrashTrace] writes the same file from a crash path. */
        internal const val FILE_NAME = "tg.jsonl"

        /** The legend every journal file starts with; readers skip it, agents use it. */
        val META_LINE: String = JSONObject()
            .put(
                "meta",
                JSONObject()
                    .put("journal", "tg")
                    .put("v", 1)
                    .put(
                        "fields",
                        "t=ms,dc,transport,up,down,closed,setup,dur,fault,net,attempts[];" +
                            "reason:CLOSED_BEFORE_INIT|BAD_INIT|TLS_HELLO|HTTP_CLIENT|INIT_TIMEOUT|OTHER;" +
                            "run:start|stop, died(why - the listener died, the run is closed), " +
                            "beat(main_stall_ms=missed ticks, sleep_ms=device sleep, heap_mb);" +
                            "prev_unclean:no stop marker before it (the process was killed);" +
                            "fatal:uncaught(type,msg,frames);exit:why the previous process ended(reason,ts,proc,imp);" +
                            "trim:onTrimMemory;route_dec:route decision;" +
                            "netcheck:/api probe(idx,fp);rollup:rejects/second;probe:one dial(ms,ok,route);" +
                            "config:which storage, revision, durability and load state this run uses(rev,store,port,persisted,state)",                    ),
            )
            .toString()

        internal fun isMetaLine(line: String): Boolean =
            runCatching { JSONObject(line).has("meta") }.getOrDefault(false)

        /** All lines, oldest first. Empty when nothing was ever recorded. */
        fun read(directory: File): List<String> =
            runCatching { File(directory, FILE_NAME).readLines() }.getOrDefault(emptyList())

        fun clear(directory: File): Boolean {
            val file = File(directory, FILE_NAME)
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
            // Storm instrumentation (2026-12-27): `BAD_INIT` alone cannot say whether the client held a
            // wrong key or we applied a rule of our own. The code below is a whitelisted constant of
            // ours - the refusal *text* stays out of the file (INV3), see TgRejectCause.
            if (summary.rejectReason != null) {
                TgRejectCause.of(summary.error)?.let { json.put("why", it) }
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
                // rc11: `trim` and `reject_owner` are liveness/ownership facts, not sessions - a summary
                // that counted them would report two phantom "sessions" per storm minute.
                if (json.has("meta") || json.has("probe") || json.has("run") || json.has("route_dec") || json.has("config") ||
                    json.has("netcheck") || json.has("trim") || json.has("reject_owner") || json.has("exit")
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
