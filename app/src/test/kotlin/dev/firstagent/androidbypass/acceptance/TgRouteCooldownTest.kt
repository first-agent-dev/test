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

        // Fourth session: the only route is parked. CT-I07-23.15 supersedes the rc-era
        // zero-dial silence: exactly one early probe still dials (and fails), recorded.
        now += 60_000
        val before = decisions.size
        val result = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the single early probe dials despite the park", 4, tcpDials)
        assertFalse(result is io.github.firstagentdev.byezapret.TgConnectResult.Connected)
        assertEquals(
            "the early probe is a real recorded attempt",
            TgTransportKind.DIRECT_TCP,
            (result as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.single().kind,
        )
        assertTrue(
            "an early probe is not announced as a skip",
            decisions.drop(before).none { "skipped: proven dead" in it },
        )

        // Fifth session, past the 8 s backoff but inside the lease: no dial, skip says so.
        now += 9_000
        val leasedBefore = decisions.size
        val leased = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the lease suppresses further dials", 4, tcpDials)
        assertTrue("the skip is explicit", decisions.drop(leasedBefore).any { "skipped: proven dead" in it })
        assertTrue(
            "the session no longer pays the 8 s probe",
            (leased as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.isEmpty(),
        )

        // After five minutes the probe is allowed again.
        now += TgRouteCooldown.COOLDOWN_MS
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the probe dial is paid exactly once more", 5, tcpDials)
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
    /**
     * CT-I07-23.15 (INV9, gated STEP-23.6) + adversarial F1: when EVERY cooldown route of a DC is
     * parked, exactly one early probe per lease window is granted, to the caller whose key expires
     * earliest. A caller that is not the earliest gets false WITHOUT burning the DC slot - the
     * earliest route can still claim right after (the F1 starvation). A failed probe does not
     * clear the lease; only the window (or a success) re-arms it. CF/H2 shapes never probe early,
     * and a DC with any route still diallable earns no early probe at all.
     */
    @Test
    fun earlyProbeIsSingleFlightByLease() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        // TCP parked first (expires 300_000), WS parked 10 s later (expires 310_000).
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("tcp:2") }
        now = 10_000L
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now = 20_000L

        val keys = listOf("ws:2", "tcp:2")
        assertFalse(
            "WS is not the earliest parked route: no probe, and no slot burned",
            cooldown.claimEarlyProbeFor(keys, "ws:2"),
        )
        assertTrue(
            "the earliest-expiring parked route takes the single early probe",
            cooldown.claimEarlyProbeFor(keys, "tcp:2"),
        )
        assertFalse(
            "the lease is spent for the whole DC, whichever key asks",
            cooldown.claimEarlyProbeFor(keys, "tcp:2"),
        )
        assertFalse(cooldown.claimEarlyProbeFor(keys, "ws:2"))

        // The probe fails and re-proves the route - the lease must NOT clear with it.
        cooldown.onFailure("tcp:2")
        assertFalse(
            "a failed early probe does not re-arm the slot",
            cooldown.claimEarlyProbeFor(keys, "tcp:2"),
        )

        now += TgRouteCooldown.EARLY_PROBE_LEASE_MS
        // The failed probe re-proved tcp:2 at t=20_000, pushing its expiry (320_000) past
        // ws:2's (310_000) - so the next early probe lands on ws:2.
        assertFalse(cooldown.claimEarlyProbeFor(keys, "tcp:2"))
        assertTrue(
            "after the lease window one more early probe is allowed, on the new earliest",
            cooldown.claimEarlyProbeFor(keys, "ws:2"),
        )

        // Success clears the route AND the slot: ws:2 is diallable normally again, so the DC no
        // longer earns an early probe - but tcp:2 alone (its only parked route) still does.
        cooldown.onSuccess("ws:2")
        assertFalse(cooldown.claimEarlyProbeFor(keys, "ws:2"))
        assertTrue(
            "the freed slot serves the remaining parked route when it is the DC's only one",
            cooldown.claimEarlyProbeFor(listOf("tcp:2"), "tcp:2"),
        )

        // Shapes outside the cooldown routes never earn an early probe.
        assertFalse(cooldown.claimEarlyProbeFor(listOf("cf:2", "h2:2"), "cf:2"))
        assertFalse(cooldown.claimEarlyProbeFor(emptyList(), "tcp:2"))
        assertFalse(cooldown.claimEarlyProbeFor(keys, "cf:2"))

        // A DC with a route still diallable gets no early probe - the normal chain handles it.
        val fresh = TgRouteCooldown(clock = { now })
        repeat(TgRouteCooldown.PROOF_FAILURES) { fresh.onFailure("ws:3") }
        assertFalse(fresh.claimEarlyProbeFor(listOf("ws:3", "tcp:3"), "ws:3"))
    }

    /**
     * CT-I07-23.15 chain witness: with every route of the DC parked, the chain makes exactly one
     * real dial (the early probe, recorded in `attempts`) instead of failing with zero attempts
     * for up to five minutes - and the next session inside the lease window dials nothing again.
     */
    @Test
    fun earlyProbeDialsExactlyOnceWhileAllRoutesAreParked() {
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

        // Three failing sessions prove the route dead (past the short backoff each time).
        repeat(3) {
            now += 60_000
            chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        }
        assertEquals(3, tcpDials)

        // Parked: the next session still pays exactly one dial - the early probe.
        now += 60_000
        val probeResult = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("one early-probe dial while parked", 4, tcpDials)
        val probeAttempt = (probeResult as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.single()
        assertEquals(TgTransportKind.DIRECT_TCP, probeAttempt.kind)

        // Past the backoff, inside the lease window: the chain goes back to zero dials.
        now += 9_000
        val leased = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the lease suppresses further probes", 4, tcpDials)
        assertTrue(
            (leased as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.isEmpty(),
        )
    }
    /**
     * CT-I07-23.15-fix (adversarial F1): both connectors present, both routes parked, TCP
     * expires first, and the WS short-block is absent (the post-network-reset state:
     * resetDirectWsCooldowns clears it while cooldown entries survive). The WS gate must not
     * burn the DC lease slot on a target it will not dial - exactly one TCP probe dials.
     */
    @Test
    fun earlyProbeDialsTcpWhenItExpiresFirstWithoutBurningTheSlot() {
        var now = 0L
        val cooldown = TgRouteCooldown(clock = { now })
        var wsDials = 0
        var tcpDials = 0
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> wsDials++; throw IOException("ws dead") },
            cfWsConnector = null,
            directTcpConnector = TgUpstreamConnector { _, _ -> tcpDials++; throw IOException("tcp dead") },
            cfBalancer = TgDomainBalancer(emptyList()),
            routeCooldown = cooldown,
            clockMs = { now },
        )
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("tcp:2") }
        now = 10_000L
        repeat(TgRouteCooldown.PROOF_FAILURES) { cooldown.onFailure("ws:2") }
        now = 20_000L

        val probe = chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("exactly one early-probe dial", 1, wsDials + tcpDials)
        assertEquals(TgTransportKind.DIRECT_TCP, (probe as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.single().kind)

        now += 1_000
        chain.connect(dcIdx = 2, isMediaDc = false, h2MediaEnabled = false)
        assertEquals("the lease suppresses the next session too", 1, wsDials + tcpDials)
    }

    /**
     * CT-I07-23.15-fix (adversarial F1/F2): a media DC (negative idx) proven organically through
     * the chain - WS is dialled first, so it expires first. The early probe must land on WS:
     * the media blanket exclusion must not hand the probe to nobody.
     */
    @Test
    fun earlyProbeDialsWsOnMediaDcWhenWsExpiresFirst() {
        var now = 1_000L
        var wsDials = 0
        var tcpDials = 0
        val chain = TgTransportChain(
            h2MediaConnector = null,
            directWsConnector = TgUpstreamConnector { _, _ -> wsDials++; throw IOException("ws dead") },
            cfWsConnector = null,
            directTcpConnector = TgUpstreamConnector { _, _ -> tcpDials++; throw IOException("tcp dead") },
            cfBalancer = TgDomainBalancer(emptyList()),
            clockMs = { now },
        )

        // Three sessions prove both routes dead (advancing past the WS short-block and TCP backoff).
        repeat(3) {
            now += 62_000
            chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = false)
        }
        assertEquals(3, wsDials)
        assertEquals(3, tcpDials)

        // Past the WS short-block, still parked: exactly one dial - the WS early probe.
        now += 70_000
        val probe = chain.connect(dcIdx = -2, isMediaDc = true, h2MediaEnabled = false)
        assertEquals("one early-probe dial for the parked media DC", 4, wsDials)
        assertEquals(3, tcpDials)
        assertEquals(TgTransportKind.DIRECT_WS, (probe as io.github.firstagentdev.byezapret.TgConnectResult.Failed).attempts.single().kind)
    }
}
