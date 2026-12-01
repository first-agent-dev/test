package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgConfigValidation
import io.github.firstagentdev.byezapret.TgRelayConfig
import io.github.firstagentdev.byezapret.TgRelayConfigCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

    @Test
    fun buildsEeProxyUriWhenFakeTlsDomainIsProvided() {
        val validated = TgRelayConfigCodec.validate(
            port = 2443,
            secretHex = validSecret,
            fakeTlsDomain = "example.com",
        )
        assertTrue(validated is TgConfigValidation.Accepted)
        val config = (validated as TgConfigValidation.Accepted).config
        // "example.com" in hex = 6578616d706c652e636f6d
        assertEquals(
            "tg://proxy?server=127.0.0.1&port=2443&secret=ee${validSecret}6578616d706c652e636f6d",
            config.toTelegramProxyUri(),
        )
    }

    @Test
    fun rejectsOutOfRangePortInvalidSecretAndBadDomains() {
        assertTrue(TgRelayConfigCodec.validate(port = 80, secretHex = validSecret) is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 70000, secretHex = validSecret) is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 1443, secretHex = "not-hex") is TgConfigValidation.Rejected)
        assertTrue(TgRelayConfigCodec.validate(port = 1443, secretHex = "abcd") is TgConfigValidation.Rejected)
        assertTrue(
            TgRelayConfigCodec.validate(port = 1443, secretHex = validSecret, fakeTlsDomain = "bad domain")
                is TgConfigValidation.Rejected,
        )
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
            fakeTlsDomain = "cdn.example.org",
            h2MediaEnabled = true,
            cfDomains = listOf("relay.example.net"),
        ) as TgConfigValidation.Accepted

        val encoded = TgRelayConfigCodec.encode(accepted.config)
        val decoded = TgRelayConfigCodec.decode(encoded)
        assertTrue(decoded is TgConfigValidation.Accepted)
        assertEquals(accepted.config, (decoded as TgConfigValidation.Accepted).config)

        val wrongSchema = encoded.replace("\"schemaVersion\":1", "\"schemaVersion\":99")
        assertTrue(TgRelayConfigCodec.decode(wrongSchema) is TgConfigValidation.Rejected)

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
