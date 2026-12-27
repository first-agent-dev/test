package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgAttemptStage
import io.github.firstagentdev.byezapret.TgDialProbe
import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import io.github.firstagentdev.byezapret.TgRouteCooldown
import io.github.firstagentdev.byezapret.TgRouteClass
import io.github.firstagentdev.byezapret.TgTransportChain
import io.github.firstagentdev.byezapret.TgTransportKind
import io.github.firstagentdev.byezapret.TgUpstreamConnector
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CZ-25 (партия 3, решение владельца): a route that is proven dead is parked for 5 minutes with an
 * explicit log line, instead of being re-dialled - and re-paid - in every session. Plus the measurement
 * that answers whether our own 2.5 s budget is what kills the dial.
 */
class TgRouteCooldownTest {

    @Test
    fun twoFailuresAreNotProofAndTheThirdParksTheRouteForFiveMinutes() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })

        assertTrue("a fresh route is dialled", cooldown.allow("tcp:2"))
        assertEquals(false, cooldown.onFailure("tcp:2").proven)
        assertEquals(false, cooldown.onFailure("tcp:2").proven)
        assertTrue("two failures only cost the short backoff", cooldown.allow("tcp:2"))

        val third = cooldown.onFailure("tcp:2")
        assertTrue("three failures are proof", third.proven)
        assertEquals(TgRouteCooldown.COOLDOWN_MS, third.coolingUntilMs - now)
        assertFalse("a proven-dead route is skipped", cooldown.allow("tcp:2"))

        now += TgRouteCooldown.COOLDOWN_MS - 1
        assertFalse(cooldown.allow("tcp:2"))
        now += 1
        assertTrue("after the cooldown exactly one probe is allowed", cooldown.allow("tcp:2"))

        // A failed probe re-proves the route and starts a fresh 5 minutes.
        val again = cooldown.onFailure("tcp:2")
        assertTrue(again.proven)
        assertFalse(cooldown.allow("tcp:2"))

        // A success clears everything.
        now += TgRouteCooldown.COOLDOWN_MS
        assertTrue(cooldown.allow("tcp:2"))
        cooldown.onSuccess("tcp:2")
        assertTrue(cooldown.allow("tcp:2"))
        assertEquals(0, cooldown.verdict("tcp:2").failures)
    }

    @Test
    fun theChainSkipsAProvenDeadTcpRouteAndSaysSoOutLoud() {
        var now = 1_000L
        val decisions = CopyOnWriteArrayList<String>()
        var tcpDials = 0
        val failingTcp = TgUpstreamConnector { _, _ ->
            tcpDials++
            throw IOException("connect timed out")
        }
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = null,
            cfWsConnector = null,
            directTcpConnector = failingTcp,
            cfBalancer = TgDomainBalancer(emptyList()),
            clockMs = { now },
            onRouteDecision = { decisions += it },
        )

        repeat(3) {
            now += 60_000 // past the short TCP backoff, still inside the session budget of each call
            chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        }
        assertEquals("each of the three failing sessions really dialled", 3, tcpDials)
        assertTrue("proof is announced, not silent", decisions.any { "proven dead after 3 failures" in it && "cooldown 300s" in it })

        // Fourth session: the route is parked, so no dial is made at all.
        now += 60_000
        val before = decisions.size
        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("no dial for a parked route", 3, tcpDials)
        assertTrue("the skip is explicit", decisions.drop(before).any { "skipped: proven dead" in it })
        assertFalse(result is io.github.firstagentdev.byezapret.TgConnectResult.Connected)
        assertTrue(
            "the session no longer pays the 8 s probe",
            (result as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.isEmpty(),
        )

        // After five minutes the probe is allowed again.
        now += TgRouteCooldown.COOLDOWN_MS
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the probe dial is paid exactly once more", 4, tcpDials)
    }

    @Test
    fun theDialProbeIsRateLimitedSoAStormCannotLeaveLingeringSockets() {
        var now = 0L
        val probe = TgDialProbe(clock = { now })
        assertTrue("the first dial may be measured", probe.shouldProbe())
        assertFalse(probe.shouldProbe())
        now += TgDialProbe.PROBE_EVERY_MS - 1
        assertFalse(probe.shouldProbe())
        now += 1
        assertTrue("one measurement per interval", probe.shouldProbe())
        assertEquals(30_000L, TgDialProbe.PROBE_EVERY_MS)
    }

    @Test
    fun aProbeLineIsJournalledAndNeverCountedAsASession() {
        val dir = java.nio.file.Files.createTempDirectory("tgprobe").toFile()
        var now = 5_000L
        val journal = TgJournal(dir, clock = { now })
        journal.recordProbe(TgRouteClass.KWS_MAIN, elapsedMs = 4_200, opened = false)
        now = 6_000L
        journal.recordProbe(TgRouteClass.CF_TLS, elapsedMs = 3_100, opened = true)

        val lines = TgJournal.read(dir)
        val probes = lines.filter { it.contains("\"probe\"") }
        assertEquals(2, probes.size)
        assertTrue(probes[0].contains("\"ms\":4200"))
        assertTrue("shape only: a route class, never a domain", probes[0].contains("KWS_MAIN"))

        val summary = TgJournalSummary.of(lines, sinceMs = 0L)
        assertTrue("probe lines are measurements, not sessions", summary.isEmpty)
        assertEquals(0, summary.rejected)
    }

    /** The stage of a dial cut by our budget stays UNKNOWN - the probe is what tells the truth. */
    @Test
    fun anUnobservedDialKeepsTheUnknownStage() {
        var now = 0L
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> throw java.net.SocketTimeoutException("budget") },
            cfWsConnector = null,
            directTcpConnector = null,
            cfBalancer = TgDomainBalancer(emptyList()),
            clockMs = { now++ },
        )
        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        val attempt = (result as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.single()
        assertEquals(TgTransportKind.DIRECT_WS, attempt.kind)
        assertEquals(TgAttemptStage.UNKNOWN, attempt.stage)
    }

    // ---- rc17 (RC14-11): one probe, not a fleet ------------------------------------------------

    @Test
    fun onlyOneDialIsAdmittedAfterTheCooldownExpires() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now += TgRouteCooldown.COOLDOWN_MS

        val threads = 8
        val gate = java.util.concurrent.CountDownLatch(1)
        val ready = java.util.concurrent.CountDownLatch(threads)
        val admitted = java.util.concurrent.atomic.AtomicInteger(0)
        val workers = (1..threads).map {
            Thread {
                ready.countDown()
                gate.await()
                if (cooldown.claimProbe("ws:2")) admitted.incrementAndGet()
            }.apply { start() }
        }
        ready.await(5, java.util.concurrent.TimeUnit.SECONDS)
        gate.countDown()
        workers.forEach { it.join(5_000) }

        assertEquals("the cooldown admits exactly one probe, never a fleet", 1, admitted.get())
    }

    @Test
    fun aProbeThatNeverReportsIsReleasedAfterItsLease() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now += TgRouteCooldown.COOLDOWN_MS

        assertTrue("the first caller takes the probe", cooldown.claimProbe("ws:2"))
        assertFalse("nobody else gets it", cooldown.claimProbe("ws:2"))
        assertFalse("and asking permission is not permission either", cooldown.allow("ws:2"))

        now += TgRouteCooldown.PROBE_LEASE_MS
        assertTrue(
            "a probe that died without reporting must not park the route for a whole cooldown",
            cooldown.claimProbe("ws:2"),
        )
    }

    @Test
    fun aFailedProbeStartsAFreshCooldown() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now += TgRouteCooldown.COOLDOWN_MS
        assertTrue(cooldown.claimProbe("ws:2"))

        cooldown.onFailure("ws:2")
        assertFalse("the probe failed: the route is parked again", cooldown.allow("ws:2"))
        now += TgRouteCooldown.COOLDOWN_MS
        assertTrue("and the next window hands out one probe again", cooldown.claimProbe("ws:2"))
    }

    /** rc17 (RC14-10): the probe budget is a claim; two dials must not both be measured. */
    @Test
    fun atMostOneDialIsMeasuredPerIntervalAcrossThreads() {
        val threads = 8
        val started = java.util.concurrent.CountDownLatch(threads)
        val gate = java.util.concurrent.CountDownLatch(1)
        val probe = TgDialProbe(
            clock = {
                started.countDown()
                gate.await()
                1_000L
            },
        )
        val admitted = java.util.concurrent.atomic.AtomicInteger(0)
        val workers = (1..threads).map {
            Thread {
                if (probe.shouldProbe()) admitted.incrementAndGet()
            }.apply { start() }
        }
        assertTrue(started.await(5, java.util.concurrent.TimeUnit.SECONDS))
        gate.countDown()
        workers.forEach { it.join(5_000) }

        assertEquals("one measurement per interval, whoever asks", 1, admitted.get())
    }

    /**
     * rc17 (RC14-11, found by the adversarial review of that very fix): `allow()` is asked twice per
     * decision - once for the dial, once for the diagnostic - so a query that claimed the probe spent the
     * one allowed attempt on a route that was skipped for another reason, and the route then looked busy
     * for a whole lease without a single dial.
     */
    @Test
    fun askingWhetherARouteIsAllowedDoesNotSpendItsProbe() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now += TgRouteCooldown.COOLDOWN_MS

        assertTrue("the route is not cooling any more", cooldown.allow("ws:2"))
        assertTrue("asking twice answers the same and costs nothing", cooldown.allow("ws:2"))
        assertTrue("the dial still gets the one probe", cooldown.claimProbe("ws:2"))
        assertFalse("and only the dial", cooldown.claimProbe("ws:2"))
    }
}
