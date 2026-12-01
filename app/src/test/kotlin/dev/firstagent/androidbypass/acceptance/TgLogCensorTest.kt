package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgLogCensor
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TgLogCensorTest {
    private val secret = "0123456789abcdef0123456789abcdef"

    @Test
    fun redactsRawDdAndEeSecrets() {
        val log = "Handing off raw=$secret dd=dd$secret ee=ee${secret}6578616d706c652e636f6d"
        val censored = TgLogCensor.censor(log, secrets = listOf(secret))

        assertFalse("Raw secret leaked: $censored", censored.contains(secret, ignoreCase = true))
        assertTrue(censored.contains(TgLogCensor.REDACTED_SECRET))
    }

    @Test
    fun redactsUrlAndDeepLinkQueryStrings() {
        val log = "Opening tg://proxy?server=127.0.0.1&port=1443&secret=dd$secret and https://example.com/api?token=abc123"
        val censored = TgLogCensor.censor(log, secrets = listOf(secret))

        assertFalse("Secret leaked in deep link: $censored", censored.contains(secret))
        assertFalse("Query token leaked: $censored", censored.contains("abc123"))
        assertTrue(censored.contains(TgLogCensor.REDACTED_QUERY))
    }

    @Test
    fun redactsConfiguredSensitiveDomainsCaseInsensitively() {
        val log = "Connecting to KWS2.Secret-CF.Example.NET:443 via fallback"
        val censored = TgLogCensor.censor(log, sensitiveDomains = listOf("secret-cf.example.net"))

        assertFalse("Sensitive domain leaked: $censored", censored.contains("secret-cf.example.net", ignoreCase = true))
        assertTrue(censored.contains(TgLogCensor.REDACTED_DOMAIN))
    }

    @Test
    fun redactsBareSecretWhenPrefixedDdSecretWasConfigured() {
        val bare = "0123456789abcdef0123456789abcdef"
        val censored = TgLogCensor.censor(
            message = "Leak bare=$bare and prefixed=dd$bare",
            secrets = listOf("dd$bare"),
        )
        assertFalse(censored.contains(bare))
    }
}
