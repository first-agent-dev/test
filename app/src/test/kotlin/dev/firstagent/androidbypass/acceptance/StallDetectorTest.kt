package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.Stall
import io.github.firstagentdev.byezapret.StallDetector
import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

/** CT-I07-1.3 (INV10): silence is a stall only when the server owes data. */
class StallDetectorTest {
    private fun record(size: Int, type: Int = 23): ByteArray =
        byteArrayOf(type.toByte(), 3, 3, (size shr 8).toByte(), size.toByte()) + ByteArray(size)

    private fun bytes(vararg parts: ByteArray): ByteBuffer = ByteBuffer.wrap(parts.fold(ByteArray(0)) { all, part -> all + part })

    @Test
    fun pauseIsAStallOnlyWhenTheServerOwesData() {
        val cut = StallDetector(now = 0)
        cut.fromServer(bytes(record(1000), record(1000).copyOf(400)), 100)
        cut.finish(7_100)
        assertEquals("a record is unfinished", Stall.RECORD, cut.stall)
        assertEquals(7_000L, cut.pauseMs)

        val unanswered = StallDetector(now = 0)
        unanswered.fromServer(bytes(record(1000)), 100)
        unanswered.fromApp(bytes(record(300)), 60_000)
        unanswered.finish(66_000)
        assertEquals("a request has no answer", Stall.ANSWER, unanswered.stall)
        assertEquals("the idle minute before the request does not count", 6_000L, unanswered.pauseMs)

        val idle = StallDetector(now = 0)
        idle.fromServer(bytes(record(1000)), 100)
        idle.fromApp(bytes(record(40)), 200)
        idle.finish(60_100)
        assertEquals("a short service frame is not a request", Stall.IDLE, idle.stall)

        val quick = StallDetector(now = 0)
        quick.fromServer(bytes(record(1000).copyOf(400)), 100)
        quick.fromServer(bytes(record(1000).copyOfRange(400, 1005)), 5_000)
        quick.finish(9_900)
        assertEquals("pauses under 5 s are not recorded", null, quick.stall)
    }

    @Test
    fun answeredRequestAfterAnIdleMinuteIsNotAStall() {
        val detector = StallDetector(now = 0)
        detector.fromServer(bytes(record(1000)), 100)
        detector.fromApp(bytes(record(300)), 60_100)
        detector.fromServer(bytes(record(1000)), 60_200)
        detector.finish(60_300)
        assertEquals(Stall.IDLE, detector.stall)
        assertEquals(60_000L, detector.pauseMs)
    }

    @Test
    fun appThatStoppedReadingDoesNotBlameTheServer() {
        val detector = StallDetector(now = 0)
        detector.fromServer(bytes(record(1000).copyOf(400)), 100)
        detector.appReads(false, 100)
        detector.appReads(true, 30_000)
        detector.fromServer(bytes(record(1000).copyOfRange(400, 1005)), 30_100)
        detector.finish(30_200)
        assertEquals(null, detector.stall)
    }

    @Test
    fun headersSplitAcrossReadsKeepTheRecordBoundary() {
        val stream = record(300) + record(20, type = 22)
        val detector = StallDetector(now = 0)
        stream.forEachIndexed { index, _ -> detector.fromServer(bytes(stream.copyOfRange(index, index + 1)), 100) }
        assertEquals("the last record is complete", false, detector.recordUnfinished)
        detector.finish(6_100)
        assertEquals(Stall.IDLE, detector.stall)
    }
}
