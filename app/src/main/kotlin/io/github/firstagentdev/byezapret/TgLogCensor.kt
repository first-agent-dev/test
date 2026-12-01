package io.github.firstagentdev.byezapret

/**
 * Redacts proxy secrets, query strings, and sensitive relay/CF domains before any
 * log, notification, or diagnostic output (INV3 / CT-I04-1.2).
 */
object TgLogCensor {
    const val REDACTED_SECRET: String = "[REDACTED_SECRET]"
    const val REDACTED_DOMAIN: String = "[REDACTED_DOMAIN]"
    const val REDACTED_QUERY: String = "?[REDACTED_QUERY]"

    private val QUERY_PARAM_SECRET_REGEX = Regex(
        """(?i)(secret|token|password)=([^&\s"']+)""",
    )
    private val URL_QUERY_REGEX = Regex(
        """(?i)(https?://[^\s?"']+|tg://[^\s?"']+)\?([^\s"']+)""",
    )

    fun censor(
        message: String,
        secrets: Collection<String> = emptyList(),
        sensitiveDomains: Collection<String> = emptyList(),
    ): String {
        if (message.isEmpty()) return message
        var out = message

        // 1. Redact explicit URL/deep-link query strings first (hides tg://proxy?server=...&secret=...)
        out = URL_QUERY_REGEX.replace(out) { match ->
            "${match.groupValues[1]}$REDACTED_QUERY"
        }

        // 2. Redact any standalone secret/token/password key-value pairs
        out = QUERY_PARAM_SECRET_REGEX.replace(out) { match ->
            "${match.groupValues[1]}=$REDACTED_SECRET"
        }

        // 3. Redact raw, dd-, and ee-prefixed configured secrets (case-insensitive).
        // If a caller passes "dd<32hex>" or "ee<32hex><domainHex>", also extract and redact the raw 32-hex core.
        val expandedSecrets = LinkedHashSet<String>()
        for (rawSecret in secrets) {
            val s = rawSecret.trim()
            if (s.length < 8) continue
            expandedSecrets.add(s)
            val lower = s.lowercase()
            if ((lower.startsWith("dd") || lower.startsWith("ee")) && lower.length >= 34) {
                expandedSecrets.add(lower.substring(2, 34))
            }
        }
        for (s in expandedSecrets) {
            val pattern = Regex("(?i)(?:dd|ee)?${Regex.escape(s)}[0-9a-f]*")
            out = pattern.replace(out, REDACTED_SECRET)
        }

        // 4. Redact configured sensitive domains (case-insensitive)
        for (rawDomain in sensitiveDomains) {
            val d = rawDomain.trim()
            if (d.isEmpty()) continue
            val pattern = Regex("(?i)${Regex.escape(d)}")
            out = pattern.replace(out, REDACTED_DOMAIN)
        }

        return out
    }
}
