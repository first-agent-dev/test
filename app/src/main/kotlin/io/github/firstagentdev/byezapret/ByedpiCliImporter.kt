package io.github.firstagentdev.byezapret

import java.math.BigInteger
import java.security.MessageDigest
import java.net.IDN
import org.json.JSONArray
import org.json.JSONObject

/** Deterministic, non-executing importer for the audited subset of ByeDPI's pinned CLI dialect. */
internal object ByedpiCliImporter {
    const val SCHEMA_VERSION = 1
    const val ENGINE_VERSION = "17.3"
    const val ENGINE_REVISION = "e2684772fbda45f2ff4fc220922a010370534216"

    private const val MAX_LINE_CHARS = 4096
    private const val MAX_TOKENS = 128
    private const val MAX_GROUPS = 16
    private const val MAX_OPERATIONS = 128
    private const val POSITION_CAP = 16384
    private const val REPEAT_CAP = 16
    private const val UDP_FAKE_CAP = 16

    private val longToShort = mapOf(
        "auto" to 'A',
        "mod-http" to 'M',
        "fake-offset" to 'O',
        "fake-tls-mod" to 'Q',
        "md5sig" to 'S',
        "udp-fake" to 'a',
        "disorder" to 'd',
        "oob-data" to 'e',
        "fake" to 'f',
        "tlsminor" to 'm',
        "fake-sni" to 'n',
        "oob" to 'o',
        "disoob" to 'q',
        "tlsrec" to 'r',
        "split" to 's',
        "ttl" to 't',
    )
    private val shortToLong = longToShort.entries.associate { (long, short) -> short to long }
    private val noArgumentOptions = setOf('S')
    // CT-I05-5.1: arity of ALL52 pinned-engine options (main.c options[] @ ENGINE_REVISION):
    // has_arg == 1 → the option consumes its value (attached `-V853` or detached `-V 853`).
    private val engineShortTakesValue: Set<Char> = setOf(
        '#', '/', 'A', 'B', 'C', 'H', 'I', 'K', 'L', 'M', 'O', 'P', 'Q', 'R', 'T', 'V', 'W',
        'a', 'b', 'c', 'd', 'e', 'f', 'g', 'i', 'j', 'l', 'm', 'n', 'o', 'p', 'q', 'r', 's',
        't', 'u', 'w', 'x', 'y', 'z',
    )
    private val engineLongTakesValue: Map<String, Boolean> = mapOf(
        "daemon" to false, "pidfile" to true, "no-domain" to false, "no-ipv6" to false,
        "no-udp" to false, "help" to false, "version" to false, "ip" to true, "port" to true,
        "transparent" to false, "conn-ip" to true, "buf-size" to true, "max-conn" to true,
        "debug" to true, "tfo" to false, "auto" to true, "auto-mode" to true, "cache-ttl" to true,
        "tcp-timeout" to true, "tls-timeout" to true, "copy" to true, "cache-file" to true,
        "proto" to true, "hosts" to true, "pf" to true, "round" to true, "split" to true,
        "disorder" to true, "oob" to true, "disoob" to true, "fake" to true, "md5sig" to false,
        "fake-sni" to true, "ttl" to true, "fake-data" to true, "fake-offset" to true,
        "fake-tls-mod" to true, "oob-data" to true, "mod-http" to true, "tlsrec" to true,
        "tlsminor" to true, "udp-fake" to true, "def-ttl" to true, "wait-send" to false,
        "await-int" to true, "drop-sack" to false, "protect-path" to true, "ipset" to true,
        "connect-to" to true, "rst" to false, "comment" to true, "cache-merge" to true,
    )
    // Quotes and backslash are NOT shell syntax here: grouping only / literal (CT-I05-5.1).
    private val shellMetacharacters = setOf(';', '|', '&', '$', '`')

    fun parse(line: String): ImportResult {
        val tokenized = tokenize(line)
        if (tokenized is TokenizeResult.Error) return ImportResult.Rejected(tokenized.message)
        val tokens = (tokenized as TokenizeResult.Success).tokens
        val groups = mutableListOf(MutableGroup())
        val warnings = mutableListOf<String>()
        val seenWhiteSni = mutableSetOf<String>()
        var operationCount = 0
        var index = 0

        fun currentGroup(): MutableGroup = groups.last()
        fun append(operation: ByeDpiOperation) {
            operationCount += 1
            if (operationCount > MAX_OPERATIONS) throw ImportException("Слишком много операций в стратегии")
            currentGroup().operations += operation
        }

        val skippedFlags = linkedSetOf<String>()
        val junkTokens = mutableListOf<String>()
        val hostlistValues = mutableListOf<String>()

        try {
            while (index < tokens.size) {
                val token = tokens[index]
                if (token == "--" || token == "-" || !token.startsWith('-')) {
                    // CT-I05-5.1: junk/comment at option position skips with a warning.
                    junkTokens += token
                    index += 1
                    continue
                }
                val read = readOption(tokens, index)
                if (read is OptionRead.Skipped) {
                    skippedFlags += read.flag
                    index = read.nextIndex
                    continue
                }
                if (read is OptionRead.Hostlist) {
                    hostlistValues += read.value.removePrefix(":")
                    index = read.nextIndex
                    continue
                }
                val option = read as OptionRead.Parsed
                index = option.nextIndex
                when (option.name) {
                    'A' -> {
                        if (groups.size >= MAX_GROUPS) throw ImportException("Слишком много fallback-групп")
                        groups += MutableGroup(triggers = parseTriggers(option.value!!))
                    }
                    'S' -> append(ByeDpiOperation.Md5Signature)
                    's', 'd', 'o', 'q', 'f', 'r' -> {
                        val position = parsePosition(option.value!!, optionName(option.name), warnings)
                        val mode = when (option.name) {
                            's' -> PositionMode.SPLIT
                            'd' -> PositionMode.DISORDER
                            'o' -> PositionMode.OOB
                            'q' -> PositionMode.DISOOB
                            'f' -> PositionMode.FAKE
                            else -> PositionMode.TLS_RECORD
                        }
                        append(ByeDpiOperation.Position(mode, position))
                    }
                    'O' -> append(ByeDpiOperation.FakeOffset(parsePosition(option.value!!, "fake-offset", warnings)))
                    'n' -> {
                        // CT-I05-3.4 two admitted forms: (a) the exact {sni} placeholder,
                        // (b) a literal white-SNI pool entry — normalized (strip/lowercase)
                        // and deduped here; the blocked-scope conflict check is state-dependent
                        // and re-runs at ladder step time (CT-I05-3.2).
                        val value = option.value!!
                        when {
                            value == "{sni}" -> append(ByeDpiOperation.FakeSniTarget)
                            value.startsWith("{") && value.endsWith("}") -> throw ImportException(
                                "Поддерживается только точный placeholder {sni} для --fake-sni",
                            )
                            else -> {
                                val normalized = value.trim().trimEnd('.')
                                val host = validatedHostname(normalized)
                                    ?: throw ImportException("Некорректный белый домен для --fake-sni: $value")
                                if (!seenWhiteSni.add(host)) {
                                    warnings += "Дубликат white-SNI пропущен: $host"
                                } else {
                                    append(ByeDpiOperation.FakeSniLiteral(host))
                                }
                            }
                        }
                    }
                    't' -> append(ByeDpiOperation.FakeTtl(parseBoundedPositive(option.value!!, 1, 255, "ttl")))
                    'm' -> append(ByeDpiOperation.TlsMinor(parseBoundedPositive(option.value!!, 1, 255, "tlsminor")))
                    'a' -> append(ByeDpiOperation.UdpFakeCount(parseBoundedNonNegative(option.value!!, UDP_FAKE_CAP, "udp-fake")))
                    'Q' -> append(ByeDpiOperation.FakeTlsModifiers(parseFakeTlsModifiers(option.value!!)))
                    'M' -> append(ByeDpiOperation.HttpModifiers(parseHttpModifiers(option.value!!)))
                    'e' -> append(ByeDpiOperation.OobData(parseOobCharacter(option.value!!)))
                    else -> throw ImportException("Опция ${optionName(option.name)} не поддерживается импортёром")
                }
            }
        } catch (failure: ImportException) {
            return ImportResult.Rejected(failure.message ?: "Стратегия отклонена")
        } catch (_: NumberFormatException) {
            return ImportResult.Rejected("Числовое значение имеет неверный формат")
        }

        // CT-I05-5.1: skip reports land in the existing warnings channel (notices + provenance JSON).
        if (skippedFlags.isNotEmpty()) {
            warnings += "флаги ${skippedFlags.joinToString(", ")} не поддерживаются и пропущены"
        }
        if (junkTokens.isNotEmpty()) {
            warnings += "нераспознанный текст пропущен: ${junkTokens.joinToString(" ")}"
        }

        // CT-I05-5.2: all -H values of the line union into ONE strategy-owned scope.
        val strategyHostlist = if (hostlistValues.isEmpty()) null else {
            when (val parsed = ByedpiHostlist.parse(hostlistValues.joinToString("\n"))) {
                is HostlistResult.Rejected -> return ImportResult.Rejected(parsed.reason)
                is HostlistResult.Accepted -> {
                    warnings += "область стратегии: ${parsed.hostlist.domains.size} доменов"
                    parsed.hostlist
                }
            }
        }

        if (groups.any { it.operations.isEmpty() }) {
            return ImportResult.Rejected("Каждая fallback-группа должна содержать хотя бы одну операцию")
        }
        val frozenGroups = groups.map { group -> ByeDpiGroup(group.triggers.toList(), group.operations.toList()) }
        val lineHash = sha256(line)
        val preset = ByeDpiPreset(
            id = "byedpi-${lineHash.take(16)}",
            name = "Импортированная стратегия",
            sourceLine = line,
            sourceSha256 = lineHash,
            groups = frozenGroups,
            warnings = warnings.toList(),
            strategyHostlist = strategyHostlist,
        )
        return ImportResult.Accepted(preset)
    }

    private fun tokenize(line: String): TokenizeResult {
        if (line.isBlank()) return TokenizeResult.Error("Строка стратегии пуста")
        // CT-I05-5.1: multi-line paste joins on a trailing backslash (shell continuation).
        val joined = line.replace(Regex("\\\\\\r?\\n"), "")
        if (joined.length > MAX_LINE_CHARS) return TokenizeResult.Error("Строка стратегии превышает $MAX_LINE_CHARS символов")
        if (joined.any { it == '\n' || it == '\r' || (it.isISOControl() && it != '\t') }) {
            return TokenizeResult.Error("Импорт принимает ровно одну строку без управляющих символов")
        }
        if (joined.any { it in shellMetacharacters }) {
            return TokenizeResult.Error("Shell-синтаксис запрещён; импорт принимает только аргументы ByeDPI")
        }
        // CT-I05-5.1: quotes are grouping only — stripped by the scanner; spaces inside
        // a quoted span stay in one token (`-H:"a b c"`, `-n "…"`).
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var inQuote: Char? = null
        for (ch in joined) {
            when {
                inQuote != null -> {
                    if (ch == inQuote) inQuote = null else current.append(ch)
                }
                ch == '"' || ch == '\'' -> inQuote = ch
                ch.isWhitespace() -> {
                    if (current.isNotEmpty()) {
                        tokens += current.toString()
                        current.setLength(0)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (inQuote != null) return TokenizeResult.Error("Незакрытая кавычка в строке стратегии")
        if (current.isNotEmpty()) tokens += current.toString()
        if (tokens.isEmpty()) return TokenizeResult.Error("Строка стратегии пуста")
        if (tokens.size > MAX_TOKENS) return TokenizeResult.Error("Слишком много аргументов")
        return TokenizeResult.Success(tokens)
    }

    private sealed interface OptionRead {
        data class Parsed(val name: Char, val value: String?, val nextIndex: Int) : OptionRead
        data class Skipped(val flag: String, val nextIndex: Int) : OptionRead
        data class Hostlist(val value: String, val nextIndex: Int) : OptionRead
    }

    private fun readOption(tokens: List<String>, start: Int): OptionRead {
        val token = tokens[start]
        if (token.startsWith("--")) {
            val equals = token.indexOf('=')
            val longName = if (equals >= 0) token.substring(2, equals) else token.substring(2)
            if (longName == "hosts") return readHostlistLong(token, equals, tokens, start)
            val name = longToShort[longName]
            if (name == null) {
                // CT-I05-5.1: unknown longs skip pair-wise by the engine arity table.
                val takesValue = engineLongTakesValue[longName] == true
                val nextIndex = when {
                    !takesValue || equals >= 0 -> start + 1
                    tokens.getOrNull(start + 1) != null -> start + 2
                    else -> start + 1
                }
                return OptionRead.Skipped("--$longName", nextIndex)
            }
            if (name in noArgumentOptions) {
                if (equals >= 0) throw ImportException("Опция --$longName не принимает значение")
                return OptionRead.Parsed(name, null, start + 1)
            }
            val value = if (equals >= 0) {
                token.substring(equals + 1).takeIf(String::isNotEmpty)
                    ?: throw ImportException("Для --$longName требуется значение")
            } else {
                tokens.getOrNull(start + 1) ?: throw ImportException("Для --$longName требуется значение")
            }
            return OptionRead.Parsed(name, value, if (equals >= 0) start + 1 else start + 2)
        }
        if (token.length < 2) throw ImportException("Неверная опция $token")
        val name = token[1]
        if (name == 'H') return readHostlistShort(token, tokens, start)
        if (name !in shortToLong) {
            // CT-I05-5.1: unknown shorts skip pair-wise by the engine arity table.
            val attached = token.substring(2)
            val takesValue = name in engineShortTakesValue
            val nextIndex = when {
                !takesValue || attached.isNotEmpty() -> start + 1
                tokens.getOrNull(start + 1) != null -> start + 2
                else -> start + 1
            }
            return OptionRead.Skipped("-$name", nextIndex)
        }
        if (name in noArgumentOptions) {
            if (token.length != 2) throw ImportException("Опция -$name не принимает значение")
            return OptionRead.Parsed(name, null, start + 1)
        }
        val attached = token.substring(2)
        if (attached.startsWith('=')) throw ImportException("Неверный формат короткой опции $token")
        val value = if (attached.isNotEmpty()) {
            attached
        } else {
            tokens.getOrNull(start + 1) ?: throw ImportException("Для -$name требуется значение")
        }
        return OptionRead.Parsed(name, value, if (attached.isNotEmpty()) start + 1 else start + 2)
    }

    /** CT-I05-5.2: inline `:…` values union into the strategy-owned scope; files stay INV4. */
    private fun readHostlistShort(token: String, tokens: List<String>, start: Int): OptionRead {
        val attached = token.substring(2)
        val value = if (attached.isNotEmpty()) {
            attached
        } else {
            tokens.getOrNull(start + 1) ?: throw ImportException("Для -H требуется значение")
        }
        if (!value.startsWith(":")) {
            throw ImportException("Файловые списки доменов запрещены (INV4): $value")
        }
        return OptionRead.Hostlist(value, if (attached.isNotEmpty()) start + 1 else start + 2)
    }

    private fun readHostlistLong(token: String, equals: Int, tokens: List<String>, start: Int): OptionRead {
        val value = if (equals >= 0) {
            token.substring(equals + 1).takeIf(String::isNotEmpty)
                ?: throw ImportException("Для --hosts требуется значение")
        } else {
            tokens.getOrNull(start + 1) ?: throw ImportException("Для --hosts требуется значение")
        }
        if (!value.startsWith(":")) {
            throw ImportException("Файловые списки доменов запрещены (INV4): $value")
        }
        return OptionRead.Hostlist(value, if (equals >= 0) start + 1 else start + 2)
    }

    private fun parseTriggers(value: String): List<FallbackTrigger> {
        val parts = value.split(',')
        if (parts.isEmpty() || parts.any(String::isEmpty)) throw ImportException("Пустой fallback-триггер")
        return parts.map { part ->
            when (part) {
                "t" -> FallbackTrigger.TORST
                "r" -> FallbackTrigger.REDIRECT
                "s" -> FallbackTrigger.TLS_ERROR
                "c" -> FallbackTrigger.CONNECT
                "n" -> FallbackTrigger.NONE
                else -> throw ImportException("Fallback-триггер '$part' не поддерживается")
            }
        }
    }

    private fun parsePosition(value: String, option: String, warnings: MutableList<String>): PositionSpec {
        val plus = value.indexOf('+')
        if (plus >= 0 && value.indexOf('+', plus + 1) >= 0) throw ImportException("Неверный modifier в $option")
        val positionAndRepeats = if (plus >= 0) value.substring(0, plus) else value
        val modifierText = if (plus >= 0) value.substring(plus + 1) else null
        val fields = if (positionAndRepeats.isEmpty() && modifierText != null) {
            listOf("0") // pinned parse_offset accepts modifier-only forms as position zero
        } else {
            positionAndRepeats.split(':')
        }
        if (fields.size !in 1..3 || fields.any(String::isEmpty)) throw ImportException("Неверный offset в $option")

        val parsedOffset = parseBaseZeroInteger(fields[0])
        val offset = clampSigned(parsedOffset, POSITION_CAP, "$option offset", warnings)
        var repeat: Int? = null
        var step: Int? = null
        if (fields.size >= 2) {
            val parsedRepeat = parseBaseZeroInteger(fields[1])
            if (parsedRepeat.signum() <= 0) throw ImportException("Repeat в $option должен быть больше нуля")
            repeat = clampUpper(parsedRepeat, REPEAT_CAP, "$option repeat", warnings)
        }
        if (fields.size == 3) {
            val parsedStep = parseBaseZeroInteger(fields[2])
            if (parsedStep.signum() < 0) throw ImportException("Skip/step в $option не может быть отрицательным")
            step = clampUpper(parsedStep, POSITION_CAP, "$option step", warnings)
        }

        var anchor: OffsetAnchor? = null
        var region: OffsetRegion? = null
        if (modifierText != null) {
            if (modifierText.isEmpty()) throw ImportException("Пустой modifier в $option")
            anchor = when (modifierText[0]) {
                's' -> OffsetAnchor.SNI
                'h' -> OffsetAnchor.HTTP_HOST
                'n' -> OffsetAnchor.NONE
                else -> throw ImportException("Неизвестный anchor modifier в $option")
            }
            val regionChar = modifierText.getOrNull(1)
            region = when (regionChar) {
                null -> null
                'e' -> OffsetRegion.END
                'm' -> OffsetRegion.MIDDLE
                'r' -> OffsetRegion.RANDOM
                's' -> OffsetRegion.START
                else -> null
            }
            val consumed = if (regionChar != null && region != null) 2 else 1
            val ignoredSuffix = modifierText.drop(consumed)
            if (ignoredSuffix.isNotEmpty()) {
                warnings += "Игнорируемый суффикс modifier в $option: $ignoredSuffix; поведение соответствует pinned parser"
            }
        }
        return PositionSpec(offset, repeat, step, anchor, region)
    }

    private fun parseFakeTlsModifiers(value: String): List<FakeTlsModifier> {
        return value.split(',').map { part ->
            when (part) {
                "r" -> FakeTlsModifier.RANDOMIZE
                "o" -> FakeTlsModifier.ORIGINAL
                else -> throw ImportException("Fake TLS modifier '$part' не входит в импортируемый subset")
            }
        }.also { if (it.isEmpty()) throw ImportException("Пустой Fake TLS modifier") }
    }

    private fun parseHttpModifiers(value: String): List<HttpModifier> {
        return value.split(',').map { part ->
            when (part) {
                "h" -> HttpModifier.HOST_MIX
                "d" -> HttpModifier.DOMAIN_MIX
                "r" -> HttpModifier.REMOVE_SPACE
                else -> throw ImportException("HTTP modifier '$part' не поддерживается")
            }
        }.also { if (it.isEmpty()) throw ImportException("Пустой HTTP modifier") }
    }

    private fun parseOobCharacter(value: String): Char {
        if (value.length != 1 || value[0] !in ' '..'~') {
            throw ImportException("OOB data должен быть одним печатным ASCII-символом")
        }
        return value[0]
    }

    private fun parseBoundedPositive(value: String, minimum: Int, maximum: Int, field: String): Int {
        val parsed = parseBaseZeroInteger(value)
        if (parsed < BigInteger.valueOf(minimum.toLong()) || parsed > BigInteger.valueOf(maximum.toLong())) {
            throw ImportException("$field должен быть в диапазоне $minimum…$maximum")
        }
        return parsed.toInt()
    }

    private fun parseBoundedNonNegative(value: String, maximum: Int, field: String): Int {
        val parsed = parseBaseZeroInteger(value)
        if (parsed.signum() < 0 || parsed > BigInteger.valueOf(maximum.toLong())) {
            throw ImportException("$field должен быть в диапазоне 0…$maximum")
        }
        return parsed.toInt()
    }

    private fun clampSigned(value: BigInteger, maximumMagnitude: Int, field: String, warnings: MutableList<String>): Int {
        val cap = BigInteger.valueOf(maximumMagnitude.toLong())
        val bounded = when {
            value > cap -> cap
            value < cap.negate() -> cap.negate()
            else -> value
        }
        if (bounded != value) warnings += "Значение $field ограничено: $value → $bounded"
        return bounded.toInt()
    }

    private fun clampUpper(value: BigInteger, maximum: Int, field: String, warnings: MutableList<String>): Int {
        val cap = BigInteger.valueOf(maximum.toLong())
        val bounded = value.min(cap)
        if (bounded != value) warnings += "Значение $field ограничено: $value → $bounded"
        return bounded.toInt()
    }

    /** Match the selected source's `strtol(..., 0)` numeric syntax, while rejecting unused tails. */
    private fun parseBaseZeroInteger(raw: String): BigInteger {
        val sign = when {
            raw.startsWith('-') -> -1
            raw.startsWith('+') -> 1
            else -> 1
        }
        val unsigned = if (raw.startsWith('-') || raw.startsWith('+')) raw.drop(1) else raw
        if (unsigned.isEmpty()) throw NumberFormatException("empty integer")
        val radix: Int
        val digits: String
        when {
            unsigned.startsWith("0x", ignoreCase = true) -> {
                radix = 16
                digits = unsigned.drop(2)
            }
            unsigned.length > 1 && unsigned.startsWith('0') -> {
                radix = 8
                digits = unsigned.drop(1)
            }
            else -> {
                radix = 10
                digits = unsigned
            }
        }
        if (digits.isEmpty() || digits.any { character ->
                when (radix) {
                    8 -> character !in '0'..'7'
                    10 -> character !in '0'..'9'
                    16 -> character !in '0'..'9' && character !in 'a'..'f' && character !in 'A'..'F'
                    else -> true
                }
            }) throw NumberFormatException("invalid integer")
        val value = BigInteger(digits, radix)
        return if (sign < 0) value.negate() else value
    }

    private fun optionName(short: Char): String = shortToLong[short]?.let { "--$it" } ?: "-$short"

    private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { byte -> "%02x".format(byte) }

    private sealed interface TokenizeResult {
        data class Success(val tokens: List<String>) : TokenizeResult
        data class Error(val message: String) : TokenizeResult
    }

    private data class MutableGroup(
        val triggers: List<FallbackTrigger> = emptyList(),
        val operations: MutableList<ByeDpiOperation> = mutableListOf(),
    )

    private class ImportException(message: String) : RuntimeException(message)
}

internal sealed interface ImportResult {
    data class Accepted(val preset: ByeDpiPreset) : ImportResult
    data class Rejected(val message: String) : ImportResult
}

internal data class ByeDpiPreset(
    val id: String,
    val name: String,
    val sourceLine: String,
    val sourceSha256: String,
    val groups: List<ByeDpiGroup>,
    val warnings: List<String>,
    val strategyHostlist: ByedpiHostlist? = null,
) {
    val requiredCapabilities: Set<ByeDpiCapability>
        get() = if (groups.any { group -> group.operations.any { it == ByeDpiOperation.Md5Signature } }) {
            setOf(ByeDpiCapability.TCP_MD5_SIGNATURE)
        } else {
            emptySet()
        }

    fun summary(): String = buildString {
        append("ByeDPI ").append(ByedpiCliImporter.ENGINE_VERSION)
        append(" · ").append(ByedpiCliImporter.ENGINE_REVISION)
        groups.forEachIndexed { index, group ->
            append(" · group ").append(index)
            if (group.triggers.isNotEmpty()) append(" fallback[").append(group.triggers.joinToString(",") { it.cli }).append(']')
            append(": ").append(group.operations.joinToString(" ") { it.summary() })
        }
        if (requiredCapabilities.isNotEmpty()) append(" · requires ").append(requiredCapabilities.joinToString())
    }

    /** Lower only typed fields to argv; provenance is never consulted or executed. */
    fun toNativeArgv(
        targetHostname: String? = null,
        hostlist: ByedpiHostlist? = null,
    ): List<String> = buildList {
        groups.forEachIndexed { index, group ->
            if (index > 0) {
                add("--auto")
                add(group.triggers.joinToString(",") { it.cli })
            }
            // Hostlist scope is the current native group. Repeat the same validated
            // domain set after each --auto boundary so every fallback group is scoped.
            hostlist?.toNativeArgv()?.let(::addAll)
            group.operations.forEach { addAll(it.toArgv(targetHostname)) }
        }
    }

    fun toCanonicalJson(): String {
        val engine = JSONObject()
            .put("id", "byedpi")
            .put("version", ByedpiCliImporter.ENGINE_VERSION)
            .put("revision", ByedpiCliImporter.ENGINE_REVISION)
        val provenance = JSONObject()
            .put("format", "byedpi-cli-line-v1")
            .put("sha256", sourceSha256)
            .put("sourceLine", sourceLine)
        val warningsJson = JSONArray()
        warnings.forEach { warningsJson.put(it) }
        val capabilitiesJson = JSONArray()
        requiredCapabilities.sortedBy { it.name }.forEach { capabilitiesJson.put(it.name) }
        val groupsJson = JSONArray()
        groups.forEach { group ->
            val triggers = JSONArray()
            group.triggers.forEach { triggers.put(it.name) }
            val operations = JSONArray()
            group.operations.forEach { operations.put(it.toJson()) }
            groupsJson.put(JSONObject().put("triggers", triggers).put("operations", operations))
        }
        return JSONObject()
            .put("schemaVersion", ByedpiCliImporter.SCHEMA_VERSION)
            .put("engine", engine)
            .put("preset", JSONObject().put("id", id).put("name", name))
            .put("provenance", provenance)
            .put("groups", groupsJson)
            .put("warnings", warningsJson)
            .put("requiredCapabilities", capabilitiesJson)
            .toString()
    }
}

internal data class ByeDpiGroup(
    val triggers: List<FallbackTrigger>,
    val operations: List<ByeDpiOperation>,
)

internal enum class ByeDpiCapability { TCP_MD5_SIGNATURE }

internal enum class FallbackTrigger(val cli: String) {
    TORST("t"),
    REDIRECT("r"),
    TLS_ERROR("s"),
    CONNECT("c"),
    NONE("n"),
}

internal enum class PositionMode(val cli: String) {
    SPLIT("split"),
    DISORDER("disorder"),
    OOB("oob"),
    DISOOB("disoob"),
    FAKE("fake"),
    TLS_RECORD("tlsrec"),
}

internal enum class OffsetAnchor(val cli: Char) { SNI('s'), HTTP_HOST('h'), NONE('n') }
internal enum class OffsetRegion(val cli: Char) { END('e'), MIDDLE('m'), RANDOM('r'), START('s') }
internal enum class FakeTlsModifier(val cli: String) { RANDOMIZE("r"), ORIGINAL("o") }
internal enum class HttpModifier(val cli: String) { HOST_MIX("h"), DOMAIN_MIX("d"), REMOVE_SPACE("r") }

internal data class PositionSpec(
    val offset: Int,
    val repeatCount: Int? = null,
    val step: Int? = null,
    val anchor: OffsetAnchor? = null,
    val region: OffsetRegion? = null,
) {
    fun canonical(): String = buildString {
        append(offset)
        repeatCount?.let { append(':').append(it) }
        step?.let { append(':').append(it) }
        anchor?.let {
            append('+').append(it.cli)
            region?.let { part -> append(part.cli) }
        }
    }

    fun display(): String = buildString {
        append("offset=").append(offset)
        repeatCount?.let { append(",repeat=").append(it) }
        step?.let { append(",step=").append(it) }
        anchor?.let { append(",anchor=").append(it.name.lowercase()) }
        region?.let { append(",region=").append(it.name.lowercase()) }
    }
}

internal sealed interface ByeDpiOperation {
    fun summary(): String
    fun toJson(): JSONObject
    fun toArgv(targetHostname: String? = null): List<String>

    data class Position(val mode: PositionMode, val spec: PositionSpec) : ByeDpiOperation {
        override fun summary() = "${mode.cli}(${spec.display()})"
        override fun toJson() = JSONObject()
            .put("type", "position")
            .put("mode", mode.name)
            .put("offset", spec.offset)
            .put("repeat", spec.repeatCount ?: JSONObject.NULL)
            .put("step", spec.step ?: JSONObject.NULL)
            .put("anchor", spec.anchor?.name ?: JSONObject.NULL)
            .put("region", spec.region?.name ?: JSONObject.NULL)
        override fun toArgv(targetHostname: String?) = listOf("--${mode.cli}", spec.canonical())
    }

    data class FakeOffset(val spec: PositionSpec) : ByeDpiOperation {
        override fun summary() = "fake-offset(${spec.canonical()})"
        override fun toJson() = JSONObject()
            .put("type", "fakeOffset")
            .put("offset", spec.offset)
            .put("repeat", spec.repeatCount ?: JSONObject.NULL)
            .put("step", spec.step ?: JSONObject.NULL)
            .put("anchor", spec.anchor?.name ?: JSONObject.NULL)
            .put("region", spec.region?.name ?: JSONObject.NULL)
        override fun toArgv(targetHostname: String?) = listOf("--fake-offset", spec.canonical())
    }

    data object FakeSniTarget : ByeDpiOperation {
        override fun summary() = "fake-sni({sni})"
        override fun toJson() = JSONObject().put("type", "fakeSniTarget").put("placeholder", "{sni}")
        override fun toArgv(targetHostname: String?): List<String> {
            val host = targetHostname?.let(::validatedHostname)
                ?: throw IllegalArgumentException("SNI placeholder требует проверенный target hostname")
            return listOf("--fake-sni", host)
        }
    }

    /** CT-I05-3.4 form (b): one validated literal white-SNI pool entry. */
    data class FakeSniLiteral(val host: String) : ByeDpiOperation {
        override fun summary() = "fake-sni($host)"
        override fun toJson() = JSONObject().put("type", "fakeSniLiteral").put("host", host)
        override fun toArgv(targetHostname: String?): List<String> = listOf("--fake-sni", host)
    }

    data object Md5Signature : ByeDpiOperation {
        override fun summary() = "md5sig(requires TCP_MD5SIG)"
        override fun toJson() = JSONObject().put("type", "md5Signature")
        override fun toArgv(targetHostname: String?) = listOf("--md5sig")
    }

    data class FakeTtl(val value: Int) : ByeDpiOperation {
        override fun summary() = "ttl($value)"
        override fun toJson() = JSONObject().put("type", "fakeTtl").put("value", value)
        override fun toArgv(targetHostname: String?) = listOf("--ttl", value.toString())
    }

    data class TlsMinor(val value: Int) : ByeDpiOperation {
        override fun summary() = "tlsminor($value)"
        override fun toJson() = JSONObject().put("type", "tlsMinor").put("value", value)
        override fun toArgv(targetHostname: String?) = listOf("--tlsminor", value.toString())
    }

    data class UdpFakeCount(val value: Int) : ByeDpiOperation {
        override fun summary() = "udp-fake($value)"
        override fun toJson() = JSONObject().put("type", "udpFakeCount").put("value", value)
        override fun toArgv(targetHostname: String?) = listOf("--udp-fake", value.toString())
    }

    data class FakeTlsModifiers(val values: List<FakeTlsModifier>) : ByeDpiOperation {
        override fun summary() = "fake-tls-mod(${values.joinToString(",") { it.cli }})"
        override fun toJson(): JSONObject {
            val array = JSONArray()
            values.forEach { array.put(it.name) }
            return JSONObject().put("type", "fakeTlsModifiers").put("values", array)
        }
        override fun toArgv(targetHostname: String?) = listOf("--fake-tls-mod", values.joinToString(",") { it.cli })
    }

    data class HttpModifiers(val values: List<HttpModifier>) : ByeDpiOperation {
        override fun summary() = "mod-http(${values.joinToString(",") { it.cli }})"
        override fun toJson(): JSONObject {
            val array = JSONArray()
            values.forEach { array.put(it.name) }
            return JSONObject().put("type", "httpModifiers").put("values", array)
        }
        override fun toArgv(targetHostname: String?) = listOf("--mod-http", values.joinToString(",") { it.cli })
    }

    data class OobData(val value: Char) : ByeDpiOperation {
        override fun summary() = "oob-data(${value.code})"
        override fun toJson() = JSONObject().put("type", "oobData").put("ascii", value.code)
        override fun toArgv(targetHostname: String?) = listOf("--oob-data", value.toString())
    }
}

private fun validatedHostname(hostname: String): String? {
    if (hostname.isEmpty() || hostname.endsWith('.')) return null
    val ascii = try {
        IDN.toASCII(hostname, IDN.USE_STD3_ASCII_RULES)
    } catch (_: IllegalArgumentException) {
        return null
    }.lowercase(java.util.Locale.ROOT)
    if (ascii.length !in 1..253) return null
    val labels = ascii.split('.')
    if (labels.size == 4 && labels.all { label -> label.isNotEmpty() && label.all { it in '0'..'9' } }) {
        return null // SNI host_name is a DNS name, not an IPv4 literal.
    }
    if (!labels.all { label ->
            label.length in 1..63 && label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' }
        }) return null
    return ascii
}
