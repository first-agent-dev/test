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
    fun linkSecret(): String {
        val domain = fakeTlsDomain
        return if (domain.isNullOrBlank()) {
            "dd$secretHex"
        } else {
            val domainHex = domain.toByteArray(Charsets.UTF_8)
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
            "ee$secretHex$domainHex"
        }
    }

    fun toTelegramProxyUri(): String =
        "tg://proxy?server=$host&port=$port&secret=${linkSecret()}"

    fun effectiveCfDomains(): List<String> =
        if (cfDomains.isNotEmpty()) cfDomains else TgRelayConfigCodec.defaultCfProxyDomains()

    companion object {
        const val DEFAULT_HOST: String = "127.0.0.1"
        const val DEFAULT_PORT: Int = 1443
        const val MIN_PORT: Int = 1024
        const val MAX_PORT: Int = 65535
    }
}

sealed interface TgConfigValidation {
    data class Accepted(val config: TgRelayConfig) : TgConfigValidation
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
        fakeTlsDomain: String? = null,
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
        val normalizedFakeTls = fakeTlsDomain?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (normalizedFakeTls != null && !isValidDomain(normalizedFakeTls)) {
            return TgConfigValidation.Rejected("Некорректный домен FakeTLS: $fakeTlsDomain")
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
                fakeTlsDomain = normalizedFakeTls,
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
        if (rawVersion !is Int || rawVersion != SCHEMA_VERSION) {
            return TgConfigValidation.Rejected("Неподдерживаемая версия схемы TG-прокси ($rawVersion)")
        }
        val host = root.optString("host", "")
        if (host != TgRelayConfig.DEFAULT_HOST) {
            return TgConfigValidation.Rejected("TG-прокси разрешён только на ${TgRelayConfig.DEFAULT_HOST}")
        }
        val rawPort = root.opt("port")
        if (rawPort !is Int) {
            return TgConfigValidation.Rejected("Некорректный тип порта TG-прокси")
        }
        val secretHex = root.optString("secretHex", "")
        val fakeTlsDomain = if (root.isNull("fakeTlsDomain")) null else root.optString("fakeTlsDomain", "")
        val rawH2 = root.opt("h2MediaEnabled")
        val h2Enabled = if (rawH2 is Boolean) rawH2 else true
        val domainsArray = root.optJSONArray("cfDomains")
        val domains = if (domainsArray != null) {
            List(domainsArray.length()) { index -> domainsArray.optString(index, "") }
        } else {
            emptyList()
        }
        return validate(
            port = rawPort,
            secretHex = secretHex,
            fakeTlsDomain = fakeTlsDomain,
            h2MediaEnabled = h2Enabled,
            cfDomains = domains,
        )
    }
}
