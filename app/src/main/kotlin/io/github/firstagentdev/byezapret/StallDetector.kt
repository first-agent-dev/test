package io.github.firstagentdev.byezapret

import java.nio.ByteBuffer

/** Follows TLS record boundaries by their open 5-byte headers. The content is never looked at. */
internal class TlsRecords {
    private var headerBytes = 0
    private var size = 0
    private var left = 0
    private var broken = false

    /** True while the peer still owes the rest of a record it has started. */
    val unfinished: Boolean get() = !broken && (headerBytes > 0 || left > 0)

    /** Reads from the buffer's position to its limit without moving them. */
    fun feed(bytes: ByteBuffer, onRecord: (size: Int) -> Unit = {}) {
        var at = bytes.position()
        while (at < bytes.limit() && !broken) {
            if (left > 0) {
                val step = minOf(left, bytes.limit() - at)
                left -= step
                at += step
                if (left == 0) onRecord(size)
                continue
            }
            val value = bytes.get(at++).toInt() and 0xff
            when (headerBytes++) {
                0 -> broken = value !in 20..24
                1 -> broken = value != 3
                3 -> size = value shl 8
                4 -> {
                    size = size or value
                    left = size
                    headerBytes = 0
                    if (size == 0) onRecord(0)
                }
            }
        }
    }
}

internal enum class Stall(val wire: String) { IDLE("idle"), ANSWER("answer"), RECORD("record") }

/**
 * CT-I07-1.3 (INV10): a long pause is a stall only when the server owes us data: a record is
 * unfinished, or a request has no answer. Otherwise the connection is simply idle.
 * Start it at the first byte from the server.
 */
internal class StallDetector(now: Long, private val minPauseMs: Long = 5_000) {
    private val server = TlsRecords()
    private val app = TlsRecords()
    private var answerOwed = false
    private var silentSince = now
    private var appReads = true

    /** The worst kind of pause seen so far and the longest pause of that kind. */
    var stall: Stall? = null
        private set
    var pauseMs = 0L
        private set
    val recordUnfinished: Boolean get() = server.unfinished

    fun fromServer(bytes: ByteBuffer, now: Long) {
        endPause(now)
        server.feed(bytes)
        answerOwed = false
    }

    fun fromApp(bytes: ByteBuffer, now: Long) = app.feed(bytes) { size ->
        if (size >= REQUEST_BYTES && !server.unfinished) {
            endPause(now)
            answerOwed = true
        }
    }

    /** While the app does not take data we do not read from the server either: its silence proves nothing. */
    fun appReads(reads: Boolean, now: Long) {
        if (reads) silentSince = now
        appReads = reads
    }

    fun finish(now: Long) = endPause(now)

    private fun endPause(now: Long) {
        val pause = now - silentSince
        silentSince = now
        if (!appReads || pause < minPauseMs) return
        val kind = if (server.unfinished) Stall.RECORD else if (answerOwed) Stall.ANSWER else Stall.IDLE
        val worst = stall
        if (worst == null || kind > worst) {
            stall = kind
            pauseMs = pause
        } else if (kind == worst) {
            pauseMs = maxOf(pauseMs, pause)
        }
    }

    private companion object {
        /** Service frames of HTTP/2 are shorter and are never answered with data. */
        const val REQUEST_BYTES = 100
    }
}
