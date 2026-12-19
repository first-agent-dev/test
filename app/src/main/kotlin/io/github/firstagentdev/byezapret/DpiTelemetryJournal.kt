package io.github.firstagentdev.byezapret

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.ArrayDeque
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONObject

/** Private no-backup filename; diagnostic history is not part of backed-up configuration. */
internal const val DPI_TELEMETRY_FILE_NAME = "dpi-telemetry-journal-v1.json"

/**
 * Bounded, same-directory atomic file persistence for the diagnostic ring. Reads never
 * allocate beyond the journal payload cap; missing data is a clean first run, while an
 * unreadable/oversized/empty existing file is returned as invalid JSON so the journal
 * surfaces recovered + incomplete-history truth. A failed sync/atomic rename is false.
 */
internal class FileTelemetryPersistence(
    private val file: File,
) : JsonPayloadPersistence {
    override fun read(): String? {
        return try {
            if (!file.exists()) return null
            if (!file.isFile || file.length() <= 0L || file.length() > DpiTelemetryJournal.MAX_PAYLOAD_BYTES) {
                return CORRUPT_PAYLOAD
            }
            FileInputStream(file).use { input ->
                val bytes = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (total <= DpiTelemetryJournal.MAX_PAYLOAD_BYTES) {
                    val allowed = minOf(buffer.size, DpiTelemetryJournal.MAX_PAYLOAD_BYTES + 1 - total)
                    val count = input.read(buffer, 0, allowed)
                    if (count < 0) break
                    total += count
                    if (total > DpiTelemetryJournal.MAX_PAYLOAD_BYTES) return CORRUPT_PAYLOAD
                    bytes.write(buffer, 0, count)
                }
                val raw = String(bytes.toByteArray(), Charsets.UTF_8)
                raw.takeUnless(String::isBlank) ?: CORRUPT_PAYLOAD
            }
        } catch (_: IOException) {
            CORRUPT_PAYLOAD
        } catch (_: SecurityException) {
            CORRUPT_PAYLOAD
        }
    }

    override fun write(rawJson: String): Boolean {
        val payload = rawJson.toByteArray(Charsets.UTF_8)
        if (payload.size > DpiTelemetryJournal.MAX_PAYLOAD_BYTES) return false
        val parent = file.absoluteFile.parentFile ?: return false
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return false
        var temporary: File? = null
        return try {
            val temp = File.createTempFile("dpi-telemetry-", ".tmp", parent)
            temporary = temp
            FileOutputStream(temp).use { output ->
                output.write(payload)
                output.flush()
                output.fd.sync()
            }
            Files.move(
                temp.toPath(),
                file.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            true
        } catch (_: Exception) {
            false
        } finally {
            temporary?.delete()
        }
    }

    private companion object {
        const val CORRUPT_PAYLOAD = "{invalid-telemetry-journal"
    }
}

/**
 * F4 (CT-I06-1.7) persist schedule: accepted offers coalesce into ONE disk tick inside
 * a ≤2 s window (no per-offer fsync); terminal rows take the prompt lane so a durable
 * snapshot lands without waiting for the window ("prompt terminal/export flush").
 */
internal interface TelemetryPersistScheduler {
    /** Queue [task] to run after [delayMs] — the coalesce window. */
    fun scheduleCoalesced(delayMs: Long, task: Runnable)

    /** Run [task] as soon as the writer lane is free — prompt terminal flush. */
    fun executePromptly(task: Runnable)
}

/** Default lane: one daemon writer thread serving both the delayed and prompt queues. */
internal class ExecutorTelemetryPersistScheduler(
    private val writer: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { task ->
            Thread(task, "dpi-telemetry-writer").apply { isDaemon = true }
        },
) : TelemetryPersistScheduler {
    override fun scheduleCoalesced(delayMs: Long, task: Runnable) {
        writer.schedule(task, delayMs, TimeUnit.MILLISECONDS)
    }

    override fun executePromptly(task: Runnable) {
        writer.execute(task)
    }
}

/**
 * CT-I06-1.7: bounded async telemetry journal.
 *
 * - `offer` is nonblocking and returns admission only (`ACCEPTED|COALESCED|REJECTED`).
 * - 64 ordinary + 8 reserved slots (72 total); each event ≤2 KiB serialized.
 * - Idempotent keys `(type, dispatchId/runId/txId/segmentId, phase)`; duplicates coalesce.
 * - Ring: ≤1000 events AND ≤2 MiB serialized rows AND ≤30 days, oldest-first eviction.
 * - When all 72 slots hold uncoalescable critical events, the oldest noncritical item is
 *   evicted or the event is rejected with `droppedCritical + historyComplete=false`;
 *   a reserved terminal is never promised always-delivered.
 * - `PERSISTED|MEMORY_ONLY|REJECTED` truth arrives in [health] after flush; corruption
 *   recovers to an empty ring with `JOURNAL_RECOVERED` truth.
 * - F4 (CT-I06-1.7): accepted offers coalesce into one durable write inside a ≤2 s
 *   window — no per-offer disk tick; `ENGINE_RUN_TERMINAL` and [flush] persist promptly.
 */
internal class DpiTelemetryJournal(
    private val persistence: JsonPayloadPersistence,
    private val clock: () -> Long = System::currentTimeMillis,
    private val scheduler: TelemetryPersistScheduler = ExecutorTelemetryPersistScheduler(),
) : TelemetrySink {

    private val lock = Any()
    /** Serializes every durable snapshot with Clear; never hold [lock] while doing I/O. */
    private val persistenceLock = Any()
    private val pending: ArrayDeque<TelemetryEvent> = ArrayDeque()
    private val ring: MutableList<TelemetryEvent> = mutableListOf()
    private val seenKeys: MutableSet<String> = mutableSetOf()

    private var accepted = 0L
    private var coalesced = 0L
    private var rejected = 0L
    private var droppedCritical = 0L
    private var persisted = 0L
    private var memoryOnly = 0L
    private var historyComplete = true
    private var recovered = false
    /** Invalidates snapshots captured before a successful or failed Clear attempt. */
    private var clearGeneration = 0L
    /**
     * Accepted changes not yet durably written (guarded by [lock]): a persist task skips
     * work while clean, so queued offers coalesce into ONE scheduled disk tick (inside
     * the ≤2 s window) instead of one per offer. A failed persist sets it again (the next offer re-schedules);
     * [flush] and [clear] still write immediately.
     */
    private var dirty = false
    /** One persist task queued or in flight (guarded by [lock]). */
    private var persistScheduled = false

    init {
        val loaded = decode(persistence.read())
        if (loaded == null) {
            recovered = true
            historyComplete = false
        } else {
            ring += loaded
            loaded.forEach { seenKeys += it.idempotencyKey() }
            evictLocked()
        }
    }

    override fun offer(event: TelemetryEvent): TelemetryOfferResult {
        if (event.serializedBytes() > MAX_EVENT_BYTES) {
            synchronized(lock) {
                rejected += 1
                historyComplete = false
            }
            return TelemetryOfferResult.REJECTED
        }
        val key = event.idempotencyKey()
        synchronized(lock) {
            if (key in seenKeys) {
                coalesced += 1
                return TelemetryOfferResult.COALESCED
            }
            if (!event.isCritical && pending.count { !it.isCritical } >= ORDINARY_QUEUE_SLOTS) {
                rejected += 1
                historyComplete = false
                return TelemetryOfferResult.REJECTED
            }
            if (pending.size >= MAX_QUEUE_SLOTS) {
                // The 8 reserved slots are available to critical rows only. At total
                // capacity, evict the oldest noncritical/coalescable row or reject the
                // critical row with honest droppedCritical/incomplete-history truth.
                val evictable = pending.firstOrNull { !it.isCritical }
                if (evictable != null) {
                    pending.remove(evictable)
                    seenKeys.remove(evictable.idempotencyKey())
                } else {
                    rejected += 1
                    droppedCritical += 1
                    historyComplete = false
                    return TelemetryOfferResult.REJECTED
                }
            }
            pending.addLast(event)
            seenKeys += key
            accepted += 1
            dirty = true
        }
        // F4 (CT-I06-1.7): accepted offers coalesce into ONE disk tick inside the ≤2 s
        // window — no per-offer fsync. ENGINE_RUN_TERMINAL takes the prompt lane so the
        // durable snapshot never waits out the window ("prompt terminal flush").
        val lane = synchronized(lock) {
            when {
                event.type == TelemetryEventType.ENGINE_RUN_TERMINAL -> {
                    persistScheduled = true
                    Lane.PROMPT
                }
                !persistScheduled -> {
                    persistScheduled = true
                    Lane.COALESCED
                }
                else -> Lane.NONE
            }
        }
        when (lane) {
            Lane.PROMPT -> scheduler.executePromptly(persistTask)
            Lane.COALESCED -> scheduler.scheduleCoalesced(PERSIST_COALESCE_WINDOW_MS, persistTask)
            Lane.NONE -> Unit
        }
        return TelemetryOfferResult.ACCEPTED
    }

    /** Single persist body shared by the coalesce and prompt lanes (single-writer). */
    private val persistTask = Runnable {
        synchronized(lock) { persistScheduled = false }
        drain()
        val needsPersist = synchronized(lock) {
            val wasDirty = dirty
            if (wasDirty) dirty = false
            wasDirty
        }
        if (needsPersist && !persistSnapshot()) {
            // Failed write: memoryOnly truth is set inside persistSnapshot; stay
            // dirty so the next accepted offer re-schedules a write attempt.
            synchronized(lock) { dirty = true }
        }
    }

    private enum class Lane { NONE, COALESCED, PROMPT }

    /** Bounded fence: drains and persists the current ring; `false` = memory-only truth. */
    fun flush(): Boolean {
        drain()
        val ok = persistSnapshot()
        if (ok) synchronized(lock) { dirty = false }
        return ok
    }

    fun events(): List<TelemetryEvent> = synchronized(lock) { ring.toList() }

    fun health(): TelemetryHealth = synchronized(lock) {
        TelemetryHealth(
            accepted = accepted,
            coalesced = coalesced,
            rejected = rejected,
            droppedCritical = droppedCritical,
            historyComplete = historyComplete,
            persisted = persisted,
            memoryOnly = memoryOnly,
            recovered = recovered,
        )
    }

    /**
     * Clear only telemetry-derived data and durably fence older async snapshots.
     * Returns false when the cleared state could not be persisted; memory then remains
     * empty but health is degraded because a process restart may recover prior rows.
     */
    fun clear(): Boolean = synchronized(persistenceLock) {
        synchronized(lock) {
            clearGeneration += 1L
            pending.clear()
            ring.clear()
            seenKeys.clear()
            historyComplete = true
            dirty = true
        }
        val ok = runCatching { persistence.write(encode(emptyList())) }.getOrDefault(false)
        synchronized(lock) {
            if (ok) {
                accepted = 0L
                coalesced = 0L
                rejected = 0L
                droppedCritical = 0L
                persisted = 0L
                memoryOnly = 0L
                recovered = false
                historyComplete = true
                dirty = false
            } else {
                memoryOnly += 1L
                historyComplete = false
            }
        }
        ok
    }

    private fun drain() {
        synchronized(lock) {
            while (pending.isNotEmpty()) {
                ring += pending.removeFirst()
            }
            evictLocked()
        }
    }

    private fun persistSnapshot(): Boolean {
        val (snapshot, snapshotGeneration, snapshotCount) = synchronized(lock) {
            Triple(encode(ring.toList()), clearGeneration, ring.size)
        }
        val writeResult = synchronized(persistenceLock) {
            val stillCurrent = synchronized(lock) { snapshotGeneration == clearGeneration }
            if (!stillCurrent) null else runCatching { persistence.write(snapshot) }.getOrDefault(false)
        }
        // Clear superseded this writer before it reached disk; its own durable write is
        // ordered after this fence, so a skipped stale snapshot is not a persistence error.
        if (writeResult == null) return true
        synchronized(lock) {
            if (snapshotGeneration == clearGeneration) {
                if (writeResult) {
                    persisted = snapshotCount.toLong()
                } else {
                    memoryOnly += 1
                    historyComplete = false
                }
            }
        }
        return writeResult
    }

    private fun evictLocked() {
        val cutoff = clock() - MAX_AGE_MS
        val expired = ring.filter { it.timestampMs < cutoff }
        if (expired.isNotEmpty()) {
            ring.removeAll(expired.toSet())
            expired.forEach { seenKeys.remove(it.idempotencyKey()) }
        }
        while (ring.isNotEmpty()) {
            val bytes = ring.sumOf { it.serializedBytes() }
            val tooMany = ring.size > MAX_EVENTS
            val tooBig = bytes > MAX_RING_BYTES
            if (!tooMany && !tooBig) break
            val evicted = ring.removeAt(0)
            seenKeys.remove(evicted.idempotencyKey())
        }
    }

    private fun encode(events: List<TelemetryEvent>): String {
        val array = JSONArray()
        events.forEach { event ->
            val payload = JSONObject()
            event.payload.forEach { (key, value) -> payload.put(key, value) }
            array.put(
                JSONObject().apply {
                    put("type", event.type.name)
                    put("timestampMs", event.timestampMs)
                    put("dispatchId", event.dispatchId ?: JSONObject.NULL)
                    put("runId", event.runId ?: JSONObject.NULL)
                    put("txId", event.txId ?: JSONObject.NULL)
                    put("segmentId", event.segmentId ?: JSONObject.NULL)
                    put("phase", event.phase ?: JSONObject.NULL)
                    put("payload", payload)
                },
            )
        }
        return JSONObject().apply {
            put("schemaVersion", PAYLOAD_VERSION)
            put("events", array)
        }.toString()
    }

    /** Null = corrupt payload (fail closed to empty + recovered truth). */
    private fun decode(raw: String?): List<TelemetryEvent>? {
        if (raw.isNullOrBlank()) return emptyList()
        if (raw.toByteArray(Charsets.UTF_8).size > MAX_PAYLOAD_BYTES) return null
        return runCatching {
            val root = JSONObject(raw)
            if (root.optInt("schemaVersion", -1) != PAYLOAD_VERSION) return@runCatching null
            val array = root.getJSONArray("events")
            (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                val payloadObj = obj.getJSONObject("payload")
                val payload = mutableMapOf<String, String>()
                val keys = payloadObj.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    payload[key] = payloadObj.getString(key)
                }
                TelemetryEvent(
                    type = TelemetryEventType.valueOf(obj.getString("type")),
                    timestampMs = obj.getLong("timestampMs"),
                    dispatchId = obj.optString("dispatchId", "").takeIf { it.isNotEmpty() },
                    runId = if (obj.isNull("runId")) null else obj.getLong("runId"),
                    txId = obj.optString("txId", "").takeIf { it.isNotEmpty() },
                    segmentId = if (obj.isNull("segmentId")) null else obj.getLong("segmentId"),
                    phase = obj.optString("phase", "").takeIf { it.isNotEmpty() },
                    payload = payload,
                )
            }
        }.getOrNull()
    }

    companion object {
        const val ORDINARY_QUEUE_SLOTS = 64
        const val MAX_QUEUE_SLOTS = 72
        const val MAX_EVENT_BYTES = 2 * 1024
        const val MAX_EVENTS = 1_000
        const val MAX_RING_BYTES = 2 * 1024 * 1024
        const val MAX_PAYLOAD_BYTES = 2 * 1024 * 1024
        const val MAX_AGE_MS = 30L * 24L * 60L * 60L * 1000L
        const val PAYLOAD_VERSION = 1
        /** F4 (CT-I06-1.7): coalesce window — one disk tick per burst, ≤2 s durability. */
        const val PERSIST_COALESCE_WINDOW_MS = 1_000L
    }
}
