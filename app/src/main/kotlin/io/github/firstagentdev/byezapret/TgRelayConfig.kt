package io.github.firstagentdev.byezapret

import java.security.SecureRandom
import org.json.JSONArray
import org.json.JSONObject

data class TgRelayConfig(
    val schemaVersion: Int = TgRelayConfigCodec.SCHEMA_VERSION,
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val secretHex: String,
    val fakeTlsDomain: String? = null,
    val h2MediaEnabled: Boolean = true,
    val cfDomains: List<String> = emptyList(),
) {
    /**
     * CZ-20: the link always carries the obf2 (`dd`) secret. The relay only speaks obf2, so an `ee`
     * (FakeTLS) link is a dead link, and fake-TLS could only mask the loopback hop - the hop the
     * carrier never sees. [fakeTlsDomain] stays in the schema for older files and is dropped on
     * load ([TgConfigStore]), never used to build a link.
     */
    fun linkSecret(): String = "dd$secretHex"

    fun toTelegramProxyUri(): String =
        "tg://proxy?server=$host&port=$port&secret=${linkSecret()}"

    fun effectiveCfDomains(): List<String> =
        if (cfDomains.isNotEmpty()) cfDomains else TgRelayConfigCodec.defaultCfProxyDomains()

    /**
     * rc16 (D-rc16-1): does [other] describe the **same run** - the same link and the same effective
     * route settings? A busy relay may only adopt a start that asks for what it already does. Two
     * configs differing in domains, H2 or the (legacy) fake-TLS field are different runs even when the
     * port matches, and announcing READY for them would describe a run that does not exist.
     *
     * The comparison is on [effectiveCfDomains] so "default list" and "the same list written out"
     * compare equal - the relay cannot tell them apart, and neither should this.
     */
    fun sameRunAs(other: TgRelayConfig): Boolean =
        schemaVersion == other.schemaVersion &&
            host == other.host &&
            port == other.port &&
            secretHex == other.secretHex &&
            fakeTlsDomain == other.fakeTlsDomain &&
            h2MediaEnabled == other.h2MediaEnabled &&
            effectiveCfDomains() == other.effectiveCfDomains()

    companion object {
        const val DEFAULT_HOST: String = "127.0.0.1"
        const val DEFAULT_PORT: Int = 1443
        const val MIN_PORT: Int = 1024
        const val MAX_PORT: Int = 65535
    }
}

sealed interface TgConfigValidation {
    /**
     * [droppedFakeTlsDomain] is the legacy `fakeTlsDomain` found on disk: reported to the owner
     * once, then dropped - the accepted config never carries it (CZ-20).
     */
    data class Accepted(
        val config: TgRelayConfig,
        val droppedFakeTlsDomain: String? = null,
    ) : TgConfigValidation

    /**
     * CZ-23: JSON written by another schema version. This is an honest state, not damage: the owner
     * decides what happens next, the secret is never rotated behind his back.
     */
    data class OldSchema(val version: Int?) : TgConfigValidation

    data class Rejected(val reason: String) : TgConfigValidation
}

/**
 * Pure-Kotlin validator, link builder, and versioned JSON codec for TG relay config
 * (INV4 / CT-I04-1.1).
 */
object TgRelayConfigCodec {
    const val SCHEMA_VERSION: Int = 1

    private val SECRET_REGEX = Regex("^[0-9a-f]{32}$")
    private val DOMAIN_REGEX = Regex("^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$")
    private val secureRandom = SecureRandom()

    fun generateSecretHex(): String {
        val bytes = ByteArray(16)
        secureRandom.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    fun isValidDomain(domain: String): Boolean =
        DOMAIN_REGEX.matches(domain.trim().lowercase())

    /**
     * Exact port of upstream Flowseal/tg-ws-proxy `_dd(s)` decoder for obfuscated CF proxy domains.
     * Decodes Caesar-shifted `.com` entries into `.co.uk` domains and validates the output.
     */
    fun decodeCfEncodedDomain(encoded: String): String {
        val s = encoded.trim()
        if (!s.endsWith(".com")) return s
        val prefix = s.dropLast(4)
        val shift = prefix.count { it.isLetter() }
        val decodedPrefix = buildString(prefix.length) {
            for (ch in prefix) {
                if (ch.isLetter()) {
                    val base = if (ch > '`') 'a'.code else 'A'.code
                    val shifted = ((ch.code - base - shift) % 26 + 26) % 26 + base
                    append(shifted.toChar())
                } else {
                    append(ch)
                }
            }
        }
        return "$decodedPrefix.co.uk"
    }

    private val UPSTREAM_CFPROXY_ENC: List<String> = listOf(
        "virkgj.com",
        "vmmzovy.com",
        "mkuosckvso.com",
        "zaewayzmplad.com",
        "twdmbzcm.com",
        "awzwsldi.com",
        "clngqrflngqin.com",
        "tjacxbqtj.com",
        "bxaxtxmrw.com",
        "dmohrsgmohcrwb.com",
        "vwbmtmoi.com",
        "khgrre.com",
        "ulihssf.com",
        "tmhqsdqmfpmk.com",
        "xwuwoqbm.com",
        "orgcnunpj.com",
        "zhkuldz.com",
        "zypoljnslxa.com",
        "efabnxaowuzs.com",
        "zaftuzsftqdq.com",
    )

    private val DECODED_DEFAULT_CF_DOMAINS: List<String> by lazy {
        UPSTREAM_CFPROXY_ENC
            .map { decodeCfEncodedDomain(it).lowercase() }
            .filter { isValidDomain(it) }
            .distinct()
    }

    fun defaultCfProxyDomains(): List<String> = DECODED_DEFAULT_CF_DOMAINS

    /**
     * Compatibility decoder for upstream domain feeds (e.g. Base64 or newline/comma-separated lists):
     * returns only strictly validated plain domain names (CT-I04-1.1).
     */
    fun decodeUpstreamDomains(rawFeed: String): List<String> {
        val trimmed = rawFeed.trim()
        if (trimmed.isEmpty()) return emptyList()
        val decodedText = try {
            val base64Clean = trimmed.replace("\n", "").replace("\r", "").replace(" ", "")
            if (base64Clean.length >= 4 && base64Clean.length % 4 == 0 &&
                base64Clean.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '=' } &&
                !base64Clean.contains('.')
            ) {
                String(java.util.Base64.getDecoder().decode(base64Clean), Charsets.UTF_8)
            } else {
                trimmed
            }
        } catch (_: IllegalArgumentException) {
            trimmed
        }
        val result = LinkedHashSet<String>()
        for (token in decodedText.split(',', ';', '\n', '\r', ' ', '\t')) {
            val candidate = token.trim().lowercase()
            if (isValidDomain(candidate)) {
                result.add(candidate)
            }
        }
        return result.toList()
    }

    fun validate(
        port: Int,
        secretHex: String,
        h2MediaEnabled: Boolean = true,
        cfDomains: List<String> = emptyList(),
    ): TgConfigValidation {
        if (port !in TgRelayConfig.MIN_PORT..TgRelayConfig.MAX_PORT) {
            return TgConfigValidation.Rejected(
                "Порт TG-прокси должен быть в диапазоне ${TgRelayConfig.MIN_PORT}..${TgRelayConfig.MAX_PORT}",
            )
        }
        val normalizedSecret = secretHex.trim().lowercase()
        if (!SECRET_REGEX.matches(normalizedSecret)) {
            return TgConfigValidation.Rejected(
                "Секрет TG-прокси должен состоять ровно из 32 hex-символов",
            )
        }
        val normalizedDomains = mutableListOf<String>()
        for (raw in cfDomains) {
            val d = raw.trim().lowercase()
            if (d.isEmpty()) continue
            if (!isValidDomain(d)) {
                return TgConfigValidation.Rejected("Некорректный CF-домен: $raw")
            }
            if (d !in normalizedDomains) normalizedDomains += d
        }
        return TgConfigValidation.Accepted(
            TgRelayConfig(
                schemaVersion = SCHEMA_VERSION,
                host = TgRelayConfig.DEFAULT_HOST,
                port = port,
                secretHex = normalizedSecret,
                fakeTlsDomain = null,
                h2MediaEnabled = h2MediaEnabled,
                cfDomains = normalizedDomains,
            ),
        )
    }

    fun encode(config: TgRelayConfig): String = JSONObject()
        .put("schemaVersion", config.schemaVersion)
        .put("host", config.host)
        .put("port", config.port)
        .put("secretHex", config.secretHex)
        .put("fakeTlsDomain", config.fakeTlsDomain ?: JSONObject.NULL)
        .put("h2MediaEnabled", config.h2MediaEnabled)
        .put("cfDomains", JSONArray(config.cfDomains))
        .toString()

    fun decode(rawJson: String?): TgConfigValidation {
        if (rawJson.isNullOrBlank()) {
            return TgConfigValidation.Rejected("Пустая конфигурация TG-прокси")
        }
        val root = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return TgConfigValidation.Rejected("Повреждённый JSON конфигурации TG-прокси")
        }
        val rawVersion = root.opt("schemaVersion")
        if (rawVersion !is Int) {
            return TgConfigValidation.Rejected("Повреждённая версия схемы TG-прокси ($rawVersion)")
        }
        // CZ-23: another schema is a state of its own, not damage - the caller decides, the secret stays.
        if (rawVersion != SCHEMA_VERSION) return TgConfigValidation.OldSchema(rawVersion)
        val host = root.optString("host", "")
        if (host != TgRelayConfig.DEFAULT_HOST) {
            return TgConfigValidation.Rejected("TG-прокси разрешён только на ${TgRelayConfig.DEFAULT_HOST}")
        }
        val rawPort = root.opt("port")
        if (rawPort !is Int) {
            return TgConfigValidation.Rejected("Некорректный тип порта TG-прокси")
        }
        val secretHex = root.optString("secretHex", "")
        // CZ-20: a legacy FakeTLS domain is reported once and dropped; it never rejects the config.
        val legacyFakeTls = if (root.isNull("fakeTlsDomain")) {
            null
        } else {
            root.optString("fakeTlsDomain", "").trim().lowercase().takeIf { it.isNotEmpty() }
        }
        val rawH2 = root.opt("h2MediaEnabled")
        val h2Enabled = if (rawH2 is Boolean) rawH2 else true
        val domainsArray = root.optJSONArray("cfDomains")
        val domains = if (domainsArray != null) {
            List(domainsArray.length()) { index -> domainsArray.optString(index, "") }
        } else {
            emptyList()
        }
        val validated = validate(
            port = rawPort,
            secretHex = secretHex,
            h2MediaEnabled = h2Enabled,
            cfDomains = domains,
        )
        return if (validated is TgConfigValidation.Accepted && legacyFakeTls != null) {
            validated.copy(droppedFakeTlsDomain = legacyFakeTls)
        } else {
            validated
        }
    }
}
