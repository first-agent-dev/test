package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgRejectReason
import io.github.firstagentdev.byezapret.TgSessionCloseCause
import io.github.firstagentdev.byezapret.TgSessionSummary
import io.github.firstagentdev.byezapret.TgStormPolicy
import io.github.firstagentdev.byezapret.TgTransportAttempt
import io.github.firstagentdev.byezapret.TgTransportKind
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I07-23.9 (INV19): the storm policy is a pure function of outcomes - per-class streaks, the
 * 50 ms x 2^n ladder capped at 1 s, and resets exactly where INV19.1 puts them. The mutation this
 * kills: delay back to 0 at any streak (tarpit dead, storm returns).
 */
class TgStormPolicyTest {

    private fun parseReject(reason: TgRejectReason = TgRejectReason.BAD_INIT) = TgSessionSummary(
        dcIdx = null,
        transportKind = null,
        bytesClientToUpstream = 0,
        bytesUpstreamToClient = 0,
        error = "x",
        closedBy = TgSessionCloseCause.HANDSHAKE_REJECTED,
        rejectReason = reason,
    )

    /** A parse the relay accepted, then could not dial (empty attempts) or did dial (non-empty). */
    private fun upstreamFailure(attempts: List<TgTransportAttempt>) = TgSessionSummary(
        dcIdx = 2,
        transportKind = null,
        bytesClientToUpstream = 0,
        bytesUpstreamToClient = 0,
        error = "x",
        closedBy = TgSessionCloseCause.UPSTREAM_ERROR,
        attempts = attempts,
    )

    private fun connected() = TgSessionSummary(
        dcIdx = 2,
        transportKind = TgTransportKind.DIRECT_WS,
        bytesClientToUpstream = 10,
        bytesUpstreamToClient = 10,
        closedBy = TgSessionCloseCause.CLIENT_EOF,
    )

    @Test
    fun streaksArePerClassAndConnectionResetsBoth() {
        val policy = TgStormPolicy()

        // The parse ladder climbs on parse rejects alone...
        assertEquals(50L, policy.onOutcome(parseReject()))
        assertEquals(100L, policy.onOutcome(parseReject()))

        // ...while the no-attempts ladder starts from its own first step: storm B parses fine on
        // every session, so a successful parse must not reset (or feed) this class.
        assertEquals(50L, policy.onOutcome(upstreamFailure(emptyList())))
        assertEquals(100L, policy.onOutcome(upstreamFailure(emptyList())))

        // The parse streak was untouched by the upstream outcomes above.
        assertEquals(200L, policy.onOutcome(parseReject()))

        // An accepted parse resets NOTHING (CHK-6): a failure that DID dial is never held, and
        // the parse ladder keeps climbing through it - in the mixed storm of journal (25) the
        // legitimate client parses fine on every session, so a parse-reset would pin this ladder.
        val dialed = listOf(TgTransportAttempt(TgTransportKind.DIRECT_WS, false))
        assertEquals("a failure that dialed is never held", 0L, policy.onOutcome(upstreamFailure(dialed)))
        assertEquals(400L, policy.onOutcome(parseReject()))

        // ...and the upstream ladder kept climbing through all of it.
        assertEquals(200L, policy.onOutcome(upstreamFailure(emptyList())))

        // A real connection resets both ladders.
        assertEquals(0L, policy.onOutcome(connected()))
        assertEquals(50L, policy.onOutcome(parseReject()))
        assertEquals(50L, policy.onOutcome(upstreamFailure(emptyList())))
    }

    @Test
    fun theLadderIsFiftyTimesPowersOfTwoCappedAtOneSecond() {
        val policy = TgStormPolicy()
        val delays = (1..8).map { policy.onOutcome(parseReject()) }
        assertEquals(listOf(50L, 100L, 200L, 400L, 800L, 1_000L, 1_000L, 1_000L), delays)
    }

    @Test
    fun tlsAndHttpShapesShareTheParseLadder() {
        val policy = TgStormPolicy()
        assertEquals(50L, policy.onOutcome(parseReject(TgRejectReason.BAD_INIT)))
        assertEquals(100L, policy.onOutcome(parseReject(TgRejectReason.TLS_HELLO)))
        assertEquals(200L, policy.onOutcome(parseReject(TgRejectReason.HTTP_CLIENT)))
    }

    @Test
    fun onlyVerdictBoundOutcomesAreHeld() {
        val policy = TgStormPolicy()
        // The peer left, the peer was silent, our own fault, a cancellation: close at once, and
        // none of them may feed a ladder (the next real reject still starts at the first step).
        assertEquals(0L, policy.onOutcome(parseReject(TgRejectReason.CLOSED_BEFORE_INIT)))
        assertEquals(0L, policy.onOutcome(parseReject(TgRejectReason.INIT_TIMEOUT)))
        assertEquals(0L, policy.onOutcome(parseReject(TgRejectReason.OTHER)))
        assertEquals(
            0L,
            policy.onOutcome(
                TgSessionSummary(
                    dcIdx = 2, transportKind = null,
                    bytesClientToUpstream = 0, bytesUpstreamToClient = 0,
                    error = "x", closedBy = TgSessionCloseCause.LOCAL_ERROR,
                ),
            ),
        )
        assertEquals(
            0L,
            policy.onOutcome(
                TgSessionSummary(
                    dcIdx = 2, transportKind = null,
                    bytesClientToUpstream = 0, bytesUpstreamToClient = 0,
                    error = "x", closedBy = TgSessionCloseCause.CANCELLED,
                ),
            ),
        )
        assertEquals("no ladder was fed by the outcomes above", 50L, policy.onOutcome(parseReject()))
    }

    @Test
    fun concurrentOutcomesStayThreadSafeAndLadderExact() {
        val policy = TgStormPolicy()
        val threads = 8
        val perThread = 250
        val start = CountDownLatch(1)
        val delays = ConcurrentLinkedQueue<Long>()
        val failures = ConcurrentLinkedQueue<Throwable>()
        val workers = (0 until threads).map {
            Thread {
                try {
                    start.await()
                    repeat(perThread) { delays += policy.onOutcome(parseReject()) }
                } catch (failure: Throwable) {
                    failures += failure
                }
            }
        }
        workers.forEach { it.start() }
        start.countDown()
        workers.forEach { it.join() }

        assertTrue("no caller may throw: ${failures.firstOrNull()}", failures.isEmpty())
        assertEquals(threads * perThread, delays.size)
        // Every delay is a ladder value; exactly the first five outcomes (one per shift below the
        // cap) are below it, the rest sit at the cap - the read+increment is atomic.
        val ladder = setOf(50L, 100L, 200L, 400L, 800L, 1_000L)
        assertTrue("every delay is on the ladder", delays.all { it in ladder })
        assertEquals(threads * perThread - 5, delays.count { it == 1_000L })
    }
}
