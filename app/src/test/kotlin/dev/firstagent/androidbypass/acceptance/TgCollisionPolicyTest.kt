package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgCollisionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I07-23.6/23.7/23.8 (INV18): the pure collision core - the zero-accepts gate, the thresholds,
 * the per-run cap, make-before-break ordering with abort semantics, and the notice lifecycle.
 * Thresholds are [допущение] per INV18.2; the structure asserted here is the contract.
 */
class TgCollisionPolicyTest {

    private var now = 0L

    private fun policy() = TgCollisionPolicy(clock = { now })

    /** Feeds [count] obf2 BAD_INIT verdicts starting at the current clock reading. */
    private fun feedBadInit(p: TgCollisionPolicy, count: Int) {
        repeat(count) { p.onVerdict(acceptedParse = false, badInit = true) }
    }

    /** A storm that satisfies every INV18.2 condition at the current clock reading. */
    private fun primeStorm(p: TgCollisionPolicy) {
        feedBadInit(p, TgCollisionPolicy.BAD_INIT_THRESHOLD)
        now += TgCollisionPolicy.WINDOW_MS
    }

    private class Effects {
        val log = mutableListOf<String>()
        var bindable: (Int) -> Boolean = { true }
        var persistable: (Int) -> Boolean = { true }
        var closeAdopted: Boolean = true
        val bind: (Int) -> Boolean = { port -> log += "bind($port)"; bindable(port) }
        val persist: (Int) -> Boolean = { port -> log += "persist($port)"; persistable(port) }
        val closeCurrent: () -> Boolean = { log += "close"; closeAdopted }
        val abort: () -> Unit = { log += "abort" }
    }

    @Test
    fun zeroAcceptsPlusBadInitStormAllowsRotation() {
        val p = policy()
        feedBadInit(p, TgCollisionPolicy.BAD_INIT_THRESHOLD)
        assertFalse("count alone is not enough: the window has not elapsed", p.rotationAllowed())

        now += TgCollisionPolicy.WINDOW_MS - 1
        assertFalse("one millisecond short of the window", p.rotationAllowed())

        now += 1
        assertTrue("500 BAD_INIT over 60 s with zero accepts", p.rotationAllowed())

        // A single accepted parse disables rotation until the next reset (INV18.4): a working
        // entry exists, the storm is the stale one's noise.
        p.onVerdict(acceptedParse = true, badInit = false)
        assertFalse("one accepted parse closes the gate", p.rotationAllowed())

        // Below the count threshold the window alone never suffices.
        val q = policy()
        now = 0L
        feedBadInit(q, TgCollisionPolicy.BAD_INIT_THRESHOLD - 1)
        now += TgCollisionPolicy.WINDOW_MS * 2
        assertFalse("499 is not 500", q.rotationAllowed())
    }

    @Test
    fun rotationAbortsWhenBindOrPersistFails() {
        // Happy path with the first candidate busy: bind(n+2) -> persist -> close, in that order.
        val p = policy()
        primeStorm(p)
        val fx = Effects()
        fx.bindable = { port -> port != 1444 }
        val rotated = p.rotate(1443, fx.bind, fx.persist, fx.closeCurrent, fx.abort)
        assertEquals(1445, rotated)
        assertEquals(listOf("bind(1444)", "bind(1445)", "persist(1445)", "close"), fx.log)

        // Persist failure: the bound candidate is aborted, the current listener is never closed,
        // and the counters survive - a retry is still allowed.
        val q = policy()
        now = 0L
        primeStorm(q)
        val fxq = Effects()
        fxq.persistable = { false }
        assertNull(q.rotate(2000, fxq.bind, fxq.persist, fxq.closeCurrent, fxq.abort))
        assertEquals(listOf("bind(2001)", "persist(2001)", "abort"), fxq.log)
        assertTrue("an aborted rotation does not reset the detector", q.rotationAllowed())

        // Every candidate busy: nothing is persisted, nothing is closed.
        val r = policy()
        now = 0L
        primeStorm(r)
        val fxr = Effects()
        fxr.bindable = { false }
        assertNull(r.rotate(3000, fxr.bind, fxr.persist, fxr.closeCurrent, fxr.abort))
        assertEquals(
            (1..TgCollisionPolicy.DEFAULT_MAX_BIND_ATTEMPTS).map { "bind(${3000 + it})" },
            fxr.log,
        )
        assertTrue(r.rotationAllowed())
    }

    /**
     * Adversarial F3 witness: when the swap itself refuses (the run was stopped/superseded
     * between bind and swap), the rotation must abort like any failed step - null result, the
     * candidate handed to abort, detector counters NOT reset, no notice raised. The pre-fix
     * policy could not even express this: `closeCurrent` was Unit, so a refused swap was
     * indistinguishable from a landed one.
     */
    @Test
    fun swapRefusalAbortsRotationWithoutResettingCounters() {
        val p = policy()
        primeStorm(p)
        val fx = Effects()
        fx.closeAdopted = false

        assertNull(p.rotate(1443, fx.bind, fx.persist, fx.closeCurrent, fx.abort))
        assertEquals(listOf("bind(1444)", "persist(1444)", "close", "abort"), fx.log)
        assertTrue("the detector survives a refused swap: a retry stays possible", p.rotationAllowed())
        assertFalse("no notice for a rotation that never landed", p.noticePending)
    }

    @Test
    fun rotationNoticeOffersConnectUntilFirstAccept() {
        val p = policy()
        primeStorm(p)
        val fx = Effects()

        assertFalse("no notice before any rotation", p.noticePending)
        assertEquals(1444, p.rotate(1443, fx.bind, fx.persist, fx.closeCurrent, fx.abort))
        assertTrue("the rotation raises the connect notice", p.noticePending)

        feedBadInit(p, 10)
        assertTrue("further rejects do not dismiss the notice", p.noticePending)

        p.onVerdict(acceptedParse = true, badInit = false)
        assertFalse("the first accepted parse dismisses it", p.noticePending)
    }

    @Test
    fun successfulRotationResetsCountersAndCountsTowardTheRunCap() {
        val p = policy()
        val fx = Effects()
        var port = 5000
        repeat(TgCollisionPolicy.MAX_ROTATIONS_PER_RUN) {
            primeStorm(p)
            val next = p.rotate(port, fx.bind, fx.persist, fx.closeCurrent, fx.abort)
            assertEquals(port + 1, next)
            port = next!!
            assertFalse("counters reset by the successful rotation", p.rotationAllowed())
        }
        primeStorm(p)
        assertFalse(
            "the 11th rotation of the run is refused however strong the storm",
            p.rotationAllowed(),
        )
        assertNull(p.rotate(port, fx.bind, fx.persist, fx.closeCurrent, fx.abort))

        p.resetRun()
        assertFalse("a new run starts with empty counters", p.rotationAllowed())
        assertFalse(p.noticePending)
    }

    @Test
    fun countersDoNotLeakAcrossResetRun() {
        val p = policy()
        primeStorm(p)
        assertTrue(p.rotationAllowed())
        p.resetRun()
        assertFalse(p.rotationAllowed())
        now += TgCollisionPolicy.WINDOW_MS
        assertFalse("the pre-reset storm is forgotten entirely", p.rotationAllowed())
    }
    /**
     * Adversarial PR-2 hardening: a LOADED port at the top of the range (65535) must never step
     * to 65536 - the invalid port would be persisted before the bind ever failed, bricking the
     * config for every later start. The rotation refuses at the range edge, counters untouched.
     */
    @Test
    fun rotationRefusesAtTheTopOfThePortRange() {
        val p = policy()
        val fx = Effects()
        primeStorm(p)
        assertTrue(p.rotationAllowed())

        val rotated = p.rotate(65535, fx.bind, fx.persist, fx.closeCurrent, fx.abort)

        assertNull("65536 is not a port", rotated)
        assertTrue(
            "nothing was bound or persisted for an invalid port: ${fx.log}",
            fx.log.none { it.startsWith("persist") || it.startsWith("bind") },
        )
        assertTrue("the counters survive the refusal", p.rotationAllowed())
    }
}
