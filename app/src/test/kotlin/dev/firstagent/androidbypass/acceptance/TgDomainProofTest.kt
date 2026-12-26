package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgDomainBalancer
import io.github.firstagentdev.byezapret.TgJournal
import io.github.firstagentdev.byezapret.TgJournalSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Batch 7: INV-TG-HEALTH-2 (a domain proven dead is parked for five minutes, like a route) and
 * INV-TG-SETUP-1 (the setup invariant is 12 s, not the unmeasured 35 s).
 */
class TgDomainProofTest {

    @Test
    fun threeConsecutiveFailuresParkTheDomainForFiveMinutes() {
        var now = 1_000L
        val balancer = TgDomainBalancer(listOf("a.example", "b.example"), clockMs = { now })
        // Two failures only cost the short cooldown: the domain is available again after 30 s.
        balancer.markFailure("a.example")
        now += 31_000
        assertTrue("two failures are not proof", balancer.nextAvailable() != null)
        balancer.markFailure("a.example")
        now += 31_000
        balancer.markFailure("a.example")
        assertTrue("the third failure is proof", balancer.provenDead("a.example"))
        val picked = balancer.nextAvailable()
        assertEquals("a proven domain must leave the queue", "b.example", picked)
        now += 299_000
        assertTrue("still parked just before five minutes", balancer.provenDead("a.example"))
        now += 2_000
        assertFalse("the park expires into a single probe", balancer.provenDead("a.example"))
    }

    @Test
    fun oneSuccessClearsTheStreakSoProofNeedsThreeFreshFailures() {
        var now = 1_000L
        val balancer = TgDomainBalancer(listOf("a.example", "b.example"), clockMs = { now })
        balancer.markFailure("a.example")
        balancer.markFailure("a.example")
        balancer.markSuccess("a.example")
        now += 31_000
        balancer.markFailure("a.example")
        balancer.markFailure("a.example")
        assertFalse("a success resets the streak", balancer.provenDead("a.example"))
    }

    @Test
    fun theSetupInvariantIsTwelveSeconds() {
        assertEquals("INV-TG-SETUP-1", 12_000L, TgJournalSummary.SETUP_BUDGET_MS)
    }
}
