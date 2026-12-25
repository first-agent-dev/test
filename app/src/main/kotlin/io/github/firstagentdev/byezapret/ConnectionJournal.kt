package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject

/** Where the relay reports finished connections. Implementations never block. */
internal interface ConnectionLog {
    fun selected(record: ConnectionRecord)

    /**
     * An attempt has come to an end: with the first byte, long before the connection itself.
     * [service] is null for a site that is not selected, and its [host] is not named.
     */
    fun decided(service: String?, host: String, strategyId: String, network: String, outcome: Outcome, ms: Long) = Unit

    /** Traffic of everything else: counted, never named. */
    fun other(outcome: Outcome, up: Long, down: Long)

    /** QUIC to one address of a selected service was closed: the app will turn to TCP. */
    fun quicClosed()
}

/**
 * CT-I07-1.5 (INV10): connection journal on the phone, one JSON line per connection.
 * Records go through a bounded queue to a single writer thread, so a slow disk never delays
 * traffic. A record that does not fit is dropped and counted. Two files, 7 days.
 */
internal class ConnectionJournal(
    private val directory: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val maxFileBytes: Long = MAX_FILE_BYTES,
    private val countersEveryMs: Long = 60_000,
) : ConnectionLog, AutoCloseable {
    private val queue = ArrayBlockingQueue<ConnectionRecord>(QUEUE_SIZE)
    private val lost = AtomicLong()
    private val counts = Counter.entries.associateWith { AtomicLong() }
    @Volatile private var closing = false
    private var nextCountersAt = 0L
    private var pruneAt = 0L
    private val writer = Thread(::write, "connection-journal").apply { isDaemon = true }

    fun start() = writer.start()

    override fun selected(record: ConnectionRecord) {
        if (!queue.offer(record)) lost.incrementAndGet()
    }

    override fun other(outcome: Outcome, up: Long, down: Long) {
        add(Counter.CONNECTIONS, 1)
        if (outcome == Outcome.OK) add(Counter.OK, 1)
        if (outcome.blamesStrategy) add(Counter.FAILED, 1)
        add(Counter.UP, up)
        add(Counter.DOWN, down)
    }

    override fun quicClosed() = add(Counter.QUIC_CLOSED, 1)

    /** Writes what is still queued, but does not hold the caller longer than [waitMs]. */
    fun close(waitMs: Long) {
        closing = true
        writer.interrupt()
        writer.join(waitMs)
    }

    override fun close() = close(CLOSE_WAIT_MS)

    private fun add(counter: Counter, value: Long) {
        counts.getValue(counter).addAndGet(value)
    }

    private fun write() {
        nextCountersAt = clock() + countersEveryMs
        while (!closing) {
            val first = try {
                queue.poll((nextCountersAt - clock()).coerceIn(1, countersEveryMs), TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                null
            }
            writeBatch(listOfNotNull(first))
        }
        writeBatch(emptyList())
    }

    private fun writeBatch(first: List<ConnectionRecord>) {
        val batch = ArrayList(first)
        queue.drainTo(batch)
        val lines = batch.mapTo(ArrayList()) { line(it.time, it.json()) }
        if (closing || clock() >= nextCountersAt) {
            nextCountersAt = clock() + countersEveryMs
            countersLine()?.let(lines::add)
        }
        val dropped = lost.getAndSet(0)
        if (dropped > 0) lines += line(clock(), JSONObject().put("lost", dropped))
        if (lines.isEmpty()) return
        try {
            // CT-I07-12.1b (INV14.2, B16/P14): shutdown is not housekeeping time - the closing batch
            // only flushes what is queued. Pruning resumes on the next run's first batch.
            if (!closing) prune()
            directory.mkdirs()
            current.appendText(lines.joinToString("") { "$it\n" })
            if (current.length() > maxFileBytes && !current.renameTo(previous)) throw IOException("cannot rotate")
        } catch (_: IOException) {
            lost.addAndGet(dropped + batch.size)
        }
    }

    private fun countersLine(): String? {
        if (counts.values.all { it.get() == 0L }) return null
        val values = JSONObject()
        counts.forEach { (counter, value) -> values.put(counter.wire, value.getAndSet(0)) }
        return line(clock(), JSONObject().put("other", values))
    }

    /** Drops lines older than [KEEP_DAYS] days: at the start and then once a day. */
    private fun prune() {
        if (clock() < pruneAt) return
        pruneAt = clock() + TimeUnit.DAYS.toMillis(1)
        val oldest = clock() - TimeUnit.DAYS.toMillis(KEEP_DAYS)
        for (file in listOf(previous, current)) {
            if (!file.isFile) continue
            val lines = file.readLines()
            val kept = lines.filter { (timeOf(it) ?: 0L) >= oldest }
            if (kept.size == lines.size) continue
            val next = File(file.path + ".tmp")
            next.writeText(kept.joinToString("") { "$it\n" })
            if (!next.renameTo(file)) throw IOException("cannot replace ${file.name}")
        }
    }

    private fun line(time: Long, body: JSONObject): String =
        body.put("time", TIME.format(Instant.ofEpochMilli(time).atZone(zone).truncatedTo(ChronoUnit.MILLIS))).toString()

    private val current get() = File(directory, CURRENT)
    private val previous get() = File(directory, PREVIOUS)

    private enum class Counter(val wire: String) {
        CONNECTIONS("connections"), OK("ok"), FAILED("failed"), UP("up"), DOWN("down"), QUIC_CLOSED("quic_closed")
    }

    companion object {
        const val DIRECTORY = "connections"
        const val SHARE_FILE_NAME = "connections.txt"
        /** An hour of watching takes about 550 KB. */
        const val MAX_FILE_BYTES = 5L * 1024 * 1024
        const val QUEUE_SIZE = 256
        private const val KEEP_DAYS = 7L
        private const val CLOSE_WAIT_MS = 1_000L
        private const val CURRENT = "connections.jsonl"
        private const val PREVIOUS = "connections.1.jsonl"
        private val TIME = DateTimeFormatter.ISO_OFFSET_DATE_TIME

        /** All lines, oldest first. Safe to call from another process while the journal is being written. */
        fun read(directory: File): List<String> = listOf(PREVIOUS, CURRENT).flatMap { name ->
            runCatching { File(directory, name).readLines() }.getOrDefault(emptyList())
        }

        /**
         * CT-I07-12.1c (INV14.3, B16/P15): the last [maxBytes] of the journal, oldest first, whole
         * lines only - the line the cut lands in is dropped, never shown halved. Bounds the memory of
         * whoever only needs the recent tail (the report); exporting still reads everything.
         */
        fun readTail(directory: File, maxBytes: Long): List<String> {
            val current = File(directory, CURRENT)
            val currentSize = if (current.isFile) current.length() else 0L
            val fromPrevious = (maxBytes - currentSize).coerceAtLeast(0L)
            val previous = if (fromPrevious == 0L) emptyList() else tailLines(File(directory, PREVIOUS), fromPrevious)
            return previous + tailLines(current, minOf(maxBytes, currentSize))
        }

        private fun tailLines(file: File, maxBytes: Long): List<String> {
            if (!file.isFile || maxBytes <= 0L) return emptyList()
            if (file.length() <= maxBytes) return runCatching { file.readLines() }.getOrDefault(emptyList())
            val buffer = ByteArray(maxBytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            runCatching {
                RandomAccessFile(file, "r").use { raf ->
                    raf.seek(file.length() - buffer.size)
                    raf.readFully(buffer)
                }
            }.getOrElse { return emptyList() }
            val from = buffer.indexOf('\n'.code.toByte()) + 1
            return String(buffer, from, buffer.size - from, Charsets.UTF_8).lines().filter { it.isNotEmpty() }
        }

        /** Works while the engine is running: the journal opens its file anew for every write. */
        fun clear(directory: File): Boolean =
            listOf(PREVIOUS, CURRENT).map { File(directory, it) }.all { !it.exists() || it.delete() }

        /** Reads only the time: the journal has tens of thousands of lines. Inside a value the quotes would be escaped. */
        fun timeOf(line: String): Long? = runCatching {
            OffsetDateTime.parse(line.substringAfter("\"time\":\"").substringBefore('"')).toInstant().toEpochMilli()
        }.getOrNull()
    }
}
