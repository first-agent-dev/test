package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgBusyStart
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * rc16 (D-rc16-1, D-rc16-5) — what a start means when the relay is already busy.
 *
 * The rc14/rc15 service compared only the port, so "Start A → Save B (same port, different domains) →
 * Start B" announced READY for B while the session was still running A. These witnesses pin the
 * decision the service now delegates to: only the *same run* is adopted, everything else is refused
 * with a reason, and a busy relay without a known config answers instead of staying silent.
 *
 * The reason strings are asserted by identity (`TgBusyStart.REASON_*`) so the wording can change in one
 * place; no witness carries a secret or a domain in an expected message.
 */
class TgBusyStartTest {

    private val secret = "0123456789abcdef0123456789abcdef"
    private val otherSecret = "fedcba9876543210fedcba9876543210"

    private fun config(
        port: Int = 1443,
        secret: String = this.secret,
        domains: List<String> = listOf("cf-edge.example.com"),
        h2: Boolean = true,
        fakeTls: String? = null,
    ): TgRelayConfig = TgRelayConfig(
        port = port,
        secretHex = secret,
        fakeTlsDomain = fakeTls,
        h2MediaEnabled = h2,
        cfDomains = domains,
    )

    @Test
    fun aSecondStartOfTheSameRunIsAdopted() {
        val active = config()
        assertEquals(TgBusyStart.Adopt, TgBusyStart.decide(active, config()))
    }

    /** The default domain list and the same list written out describe one run, not two. */
    @Test
    fun theSameRunIsRecognisedThroughTheEffectiveDomainList() {
        val explicit = TgRelayConfigCodec.defaultCfProxyDomains()
        val active = config(domains = emptyList())

        assertEquals(TgBusyStart.Adopt, TgBusyStart.decide(active, config(domains = explicit)))
        assertEquals(TgBusyStart.Adopt, TgBusyStart.decide(config(domains = explicit), active))
    }

    @Test
    fun anotherPortIsRefusedWithThatPortAndNotWithTheChangedSettingsReason() {
        val decision = TgBusyStart.decide(config(port = 1443), config(port = 1447))

        assertTrue(decision is TgBusyStart.Refuse)
        val reason = (decision as TgBusyStart.Refuse).reason
        assertTrue("the reason names the busy port", reason.contains("1443"))
        assertTrue(reason.startsWith(TgBusyStart.REASON_OTHER_PORT_PREFIX))
    }

    @Test
    fun aDifferentDomainListOnTheSamePortIsRefused() {
        val decision = TgBusyStart.decide(config(), config(domains = listOf("other-edge.example.com")))

        assertEquals(TgBusyStart.Refuse(TgBusyStart.REASON_CHANGED), decision)
    }

    @Test
    fun aDifferentH2SettingOnTheSamePortIsRefused() {
        assertEquals(
            TgBusyStart.Refuse(TgBusyStart.REASON_CHANGED),
            TgBusyStart.decide(config(h2 = true), config(h2 = false)),
        )
    }

    @Test
    fun aDifferentSecretOnTheSamePortIsRefused() {
        assertEquals(
            TgBusyStart.Refuse(TgBusyStart.REASON_CHANGED),
            TgBusyStart.decide(config(), config(secret = otherSecret)),
        )
    }

    @Test
    fun aLegacyFakeTlsDifferenceOnTheSamePortIsRefused() {
        assertEquals(
            TgBusyStart.Refuse(TgBusyStart.REASON_CHANGED),
            TgBusyStart.decide(config(), config(fakeTls = "example.com")),
        )
    }

    /** D-rc16-5: the old `when` had no branch for this and answered nothing at all. */
    @Test
    fun aBusyRelayWithNoKnownConfigAnswersInsteadOfStayingSilent() {
        assertEquals(
            TgBusyStart.Refuse(TgBusyStart.REASON_NO_ACTIVE),
            TgBusyStart.decide(active = null, incoming = config()),
        )
    }

    /** The refusal is an instruction, not a code: it never carries the secret or a domain. */
    @Test
    fun aRefusalNeverCarriesTheSecret() {
        val decision = TgBusyStart.decide(config(), config(secret = otherSecret)) as TgBusyStart.Refuse

        assertEquals(false, decision.reason.contains(otherSecret))
        assertEquals(false, decision.reason.contains(secret))
    }
}
