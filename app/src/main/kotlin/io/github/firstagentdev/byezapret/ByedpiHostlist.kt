package io.github.firstagentdev.byezapret

import java.net.IDN
import java.util.Collections
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** Parsed, app-owned domain-only input; values are never interpreted as paths or CLI text. */
internal class ByedpiHostlist private constructor(domains: List<String>) {
    val domains: List<String> = Collections.unmodifiableList(domains.toList())

    fun toNativeArgv(): List<String> = if (domains.isEmpty()) {
        emptyList()
    } else {
        // ByeDPI's -H accepts inline data with a leading colon. Newlines are native
        // data separators, so no filesystem path or user-controlled file lookup occurs.
        listOf("--hosts", ":${domains.joinToString("\n")}")
    }

    internal fun toJson(): JSONArray = JSONArray().also { array -> domains.forEach { array.put(it) } }

    companion object {
        const val MAX_ENTRIES = 256
        const val MAX_INPUT_CHARS = 16_384

        /** Restores editable hostlist text from a native argv emitted by [toNativeArgv]. */
        fun hostlistTextFromArgv(argv: List<String>): String {
            val index = argv.indexOf("--hosts")
            if (index < 0 || index + 1 >= argv.size) return ""
            val value = argv[index + 1]
            return if (value.startsWith(":")) value.substring(1) else value
        }

        fun parse(input: String): HostlistResult {
            if (input.length > MAX_INPUT_CHARS) {
                return HostlistResult.Rejected("Hostlist превышает $MAX_INPUT_CHARS символов")
            }
            if (input.any { it == '\u0000' || (it.isISOControl() && it != '\n' && it != '\r' && it != '\t') }) {
                return HostlistResult.Rejected("Hostlist содержит управляющий символ")
            }

            val domains = linkedSetOf<String>()
            input.lineSequence().forEachIndexed { index, rawLine ->
                val entry = rawLine.trim()
                if (entry.isEmpty()) return@forEachIndexed
                val domain = canonicalDomain(entry)
                    ?: return HostlistResult.Rejected("Некорректный домен hostlist, строка ${index + 1}")
                domains += domain
                if (domains.size > MAX_ENTRIES) {
                    return HostlistResult.Rejected("Hostlist превышает $MAX_ENTRIES доменов")
                }
            }
            return HostlistResult.Accepted(ByedpiHostlist(domains.toList()))
        }

        private fun canonicalDomain(value: String): String? {
            // CT-I05-1.1 normalization: trailing dots are stripped, not rejected;
            // validation still runs on the stripped entry.
            val entry = value.trimEnd('.')
            if (entry.isEmpty() || entry.any { it.isWhitespace() } || entry.any { it in ":/\\?#@[]," }) return null
            val ascii = try {
                IDN.toASCII(entry, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
            } catch (_: IllegalArgumentException) {
                return null
            }
            if (ascii.length !in 1..253) return null
            val labels = ascii.split('.')
            if (labels.size < 2 || labels.any { label ->
                    label.length !in 1..63 ||
                        !label.first().isLetterOrDigit() ||
                        !label.last().isLetterOrDigit() ||
                        label.any { it !in 'a'..'z' && it !in '0'..'9' && it != '-' }
                }) return null
            if (labels.size <= 4 && labels.all { label -> label.all(Char::isDigit) || label.matches(Regex("(?i)0x[0-9a-f]+")) }) return null
            return ascii
        }
    }
}

internal data class ByedpiConfiguration(
    val preset: ByeDpiPreset,
    val hostlist: ByedpiHostlist,
) {
    fun toNativeArgv(): List<String> = preset.toNativeArgv(hostlist = hostlist).also { arguments ->
        require(arguments.size <= MAX_NATIVE_ARGUMENTS) { "Слишком много native-аргументов в композиции" }
        require(arguments.sumOf(String::length) <= MAX_NATIVE_ARGUMENT_CHARS) {
            "Суммарная длина композиции превышает лимит native-аргументов"
        }
    }

    fun summary(): String = buildString {
        append(preset.summary())
        if (hostlist.domains.isNotEmpty()) {
            append(" · hostlist ").append(hostlist.domains.size).append(" domain(s)")
        }
    }

    fun toCanonicalJson(): String = JSONObject()
        .put("schemaVersion", ByedpiCliImporter.SCHEMA_VERSION)
        .put("strategy", JSONObject(preset.toCanonicalJson()))
        .put("hostlist", hostlist.toJson())
        .toString()

    private companion object {
        // CT-I05-1.2 capacity-by-construction floors: a full16384-char hostlist plus
        // single-group strategy headroom (V1 seed presets are single desync groups).
        // Multi-group imports repeating a full hostlist are rejected as a typed error
        // by DomainSetStore.compose before this last-resort guard is reached.
        const val MAX_NATIVE_ARGUMENTS = 320
        const val MAX_NATIVE_ARGUMENT_CHARS = 24_576
    }
}

internal sealed interface HostlistResult {
    data class Accepted(val hostlist: ByedpiHostlist) : HostlistResult
    data class Rejected(val reason: String) : HostlistResult
}
