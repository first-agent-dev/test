package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TgConfigAndLinkTest {
    private val validSecret = "0123456789abcdef0123456789abcdef"

    @Test
    fun generatesValid32HexSecretAndBuildsDdProxyUri() {
        val secret = TgRelayConfigCodec.generateSecretHex()
        assertEquals(32, secret.length)
        assertTrue(secret.matches(Regex("^[0-9a-f]{32}$")))

        val validated = TgRelayConfigCodec.validate(
            port = TgRelayConfig.DEFAULT_PORT,
            secretHex = secret,
            cfDomains = listOf("cf-edge.example.com"),
        )
        assertTrue("Expected Accepted, got $validated", validated is TgConfigValidation.Accepted)
        val config = (validated as TgConfigValidation.Accepted).config
        assertEquals(
            "tg://proxy?server=127.0.0.1&port=1443&secret=dd$secret",
            config.toTelegramProxyUri(),
        )
    }

    /**
     * CZ-20: the relay only speaks obf2, so the link is always `dd`; a legacy FakeTLS domain found on
     * disk is reported once and dropped instead of building an `ee` link that could never work.
     */
    @Test
    fun legacyFakeTlsDomainIsReportedAndNeverBuildsAnEeLink() {
        val legacyJson = """
            {"schemaVersion":1,"host":"127.0.0.1","port":2443,"secretHex":"$validSecret",
             "fakeTlsDomain":"example.com","h2MediaEnabled":true,"cfDomains":[]}
        """.trimIndent()
        val decoded = TgRelayConfigCodec.decode(legacyJson)
        assertTrue("Expected Accepted, got $decoded", decoded is TgConfigValidation.Accepted)
        val accepted = decoded as TgConfigValidation.Accepted
        assertEquals("example.com", accepted.droppedFakeTlsDomain)
        assertNull("the accepted config never carries the domain", accepted.config.fakeTlsDomain)
        assertEquals(
            "tg://proxy?server=127.0.0.1&port=2443&secret=dd$validSecret",
            accepted.config.toTelegramProxyUri(),
        )
        // No domain at all -> no notice.
        val plain = TgRelayConfigCodec.decode(TgRelayConfigCodec.encode(accepted.config))
        assertEquals(null, (plain as TgConfigValidation.Accepted).droppedFakeTlsDomain)
    }

    @Test
    fun rejectsOutOfRangePortInvalidSecretAndBadDomains() {
        assertTrue(TgRelayConfigCodec.validate(port = 80, secretHex = validSecret) is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 70000, secretHex = validSecret) is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 1443, secretHex = "not-hex") is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 1443, secretHex = "abcd") is TgConfigValidation.Rejected)
        assertTrue(
            TgRelayConfigCodec.validate(port = 1443, secretHex = validSecret, cfDomains = listOf("1.2.3.4"))
                is TgConfigValidation.Rejected,
        )
    }

    @Test
    fun roundTripsVersionedJsonAndRejectsSchemaOrHostTampering() {
        val accepted = TgRelayConfigCodec.validate(
            port = 1443,
            secretHex = validSecret,
            h2MediaEnabled = true,
            cfDomains = listOf("relay.example.net"),
        ) as TgConfigValidation.Accepted

        val encoded = TgRelayConfigCodec.encode(accepted.config)
        val decoded = TgRelayConfigCodec.decode(encoded)
        assertTrue(decoded is TgConfigValidation.Accepted)
        assertEquals(accepted.config, (decoded as TgConfigValidation.Accepted).config)

        // CZ-23: another schema version is an honest state of its own, not damage.
        val wrongSchema = encoded.replace("\"schemaVersion\":1", "\"schemaVersion\":99")
        assertEquals(
            TgConfigValidation.OldSchema(99),
            TgRelayConfigCodec.decode(wrongSchema),
        )

        val nonLoopback = encoded.replace("127.0.0.1", "0.0.0.0")
        assertTrue(TgRelayConfigCodec.decode(nonLoopback) is TgConfigValidation.Rejected)

        assertFalse(TgRelayConfigCodec.decode("{broken") is TgConfigValidation.Accepted)
    }

    @Test
    fun decodesBase64AndPlainUpstreamDomainsFilteringInvalidEntries() {
        val rawFeed = "edge1.example.com, bad domain, https://evil.example/path\nEDGE2.EXAMPLE.ORG;edge1.example.com"
        val b64Feed = java.util.Base64.getEncoder().encodeToString(rawFeed.toByteArray(Charsets.UTF_8))

        assertEquals(listOf("edge1.example.com", "edge2.example.org"), TgRelayConfigCodec.decodeUpstreamDomains(b64Feed))
        assertEquals(listOf("edge1.example.com", "edge2.example.org"), TgRelayConfigCodec.decodeUpstreamDomains(rawFeed))
    }

    @Test
    fun decodesUpstreamCfProxyDefaultDomainsWithDdDecoder() {
        val defaults = TgRelayConfigCodec.defaultCfProxyDomains()
        assertTrue("Expected at least 15 default CF proxy domains, got ${defaults.size}", defaults.size >= 15)
        assertTrue(defaults.all { it.endsWith(".co.uk") && TgRelayConfigCodec.isValidDomain(it) })
        assertEquals("noncom.org", TgRelayConfigCodec.decodeCfEncodedDomain("noncom.org"))
    }
}
