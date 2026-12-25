package io.github.firstagentdev.byezapret

import java.io.File
import java.net.IDN
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/** One checkbox group of the «Что нужно разблокировать?» screen; probe/control metadata stays hidden. */
internal data class DomainGroup(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val includeDomains: List<String>,
    val excludeDomains: List<String> = emptyList(),
    val probeTargets: List<String> = emptyList(),
    val controlDomains: List<String> = emptyList(),
)

/** Versioned, user-visible selection; `activeDomainSetHash` is a deterministic composite of normalized state. */
internal data class DomainSetSelection(
    val schemaVersion: Int,
    val groups: List<DomainGroup>,
    val customDomains: List<String>,
    val activeDomainSetHash: String,
)

internal enum class DomainEntryKind {
    EMPTY,
    IP_ADDRESS,
    CIDR,
    URL,
    WILDCARD,
    INVALID_HOSTNAME,
    TOO_MANY_ENTRIES,
    INPUT_TOO_LONG,
}

internal data class DomainEntryError(val entry: String, val kind: DomainEntryKind, val message: String)

internal sealed interface DomainSetError {

    object EmptyGroups : DomainSetError {
        override val message: String get() = "Список групп пуст — сохранение отклонено"
    }
    val message: String

    data class Entry(val error: DomainEntryError) : DomainSetError {
        override val message: String get() = error.message
    }

    data class SuffixCoveredExclude(val exclude: String, val coveredBy: String, override val message: String) : DomainSetError

    data class Capacity(val kind: DomainEntryKind, override val message: String) : DomainSetError
}

internal sealed interface NormalizeResult {
    data class Normalized(val domain: String) : NormalizeResult
    data class Rejected(val error: DomainEntryError) : NormalizeResult
}

/** Compiled runtime scope: one hostlist for every enabled group minus executable excludes. */
internal data class RuntimeScope(
    val hostlist: ByedpiHostlist,
    val activeDomainSetHash: String,
    val effectiveDomains: List<String>,
    val excludesApplied: List<String>,
) {
    val isEmptySelection: Boolean get() = effectiveDomains.isEmpty()
}

internal sealed interface CompileResult {
    data class Compiled(val scope: RuntimeScope) : CompileResult
    data class Rejected(val errors: List<DomainSetError>) : CompileResult
}

internal data class ImportDiff(
    val added: List<String>,
    val removed: List<String>,
    val invalid: List<DomainEntryError>,
)

internal sealed interface DomainSetSaveResult {
    object Saved : DomainSetSaveResult
    data class Rejected(val errors: List<DomainSetError>) : DomainSetSaveResult
    data class Failed(val reason: String) : DomainSetSaveResult
}

internal sealed interface DomainSetRead {
    data class Valid(val selection: DomainSetSelection) : DomainSetRead
    object Absent : DomainSetRead
    object Corrupt : DomainSetRead
}

internal sealed interface ComposeError {
    val message: String

    data class Hostlist(val reason: String) : ComposeError {
        override val message: String get() = reason
    }

    data class NativeTransportExceeded(val detail: String) : ComposeError {
        override val message: String get() = detail
    }

    data class Validation(val errors: List<DomainSetError>) : ComposeError {
        override val message: String get() = errors.joinToString("; ") { it.message }
    }
}

internal sealed interface ComposeResult {
    data class Composed(val configuration: ByedpiConfiguration, val argv: List<String>) : ComposeResult
    data class Rejected(val error: ComposeError) : ComposeResult
}

internal sealed interface DomainSetPersistenceRead {
    data class Text(val value: String) : DomainSetPersistenceRead
    object Missing : DomainSetPersistenceRead
    object Oversize : DomainSetPersistenceRead
}

internal interface DomainSetPersistence {
    fun read(): DomainSetPersistenceRead
    fun write(payload: String)
}

/** Atomic file persistence: temp file + move, bounded read, canonical path only. */
internal class FileDomainSetPersistence(private val file: File) : DomainSetPersistence {
    override fun read(): DomainSetPersistenceRead = when {
        !file.exists() -> DomainSetPersistenceRead.Missing
        file.length() > MAX_PERSISTENCE_BYTES -> DomainSetPersistenceRead.Oversize
        else -> DomainSetPersistenceRead.Text(file.readText(StandardCharsets.UTF_8))
    }

    override fun write(payload: String) {
        val target = file.absoluteFile
        val temp = File(target.parentFile, target.name + ".tmp")
        temp.writeText(payload, StandardCharsets.UTF_8)
        try {
            Files.move(
                temp.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private companion object {
        const val MAX_PERSISTENCE_BYTES = 1_048_576L
    }
}

/**
 * Pure-Kotlin domain-set store: typed normalization, suffix-aware exclude validation,
 * deterministic composition into one ByedpiHostlist, versioned atomic persistence and a
 * typed compose wrapper that preserves last-good instead of leaking raw require() failures.
 */
internal class DomainSetStore(private val persistence: DomainSetPersistence) {
    var lastGood: ByedpiConfiguration? = null
        private set

    fun validate(selection: DomainSetSelection): List<DomainSetError> {
        val entryErrors = entryErrors(selection)
        if (entryErrors.isNotEmpty()) return entryErrors
        return suffixErrors(selection) + capacityErrors(selection)
    }

    fun compile(selection: DomainSetSelection): CompileResult {
        val errors = validate(selection)
        if (errors.isNotEmpty()) return CompileResult.Rejected(errors)
        val includes = enabledIncludes(selection)
        val excludes = enabledExcludes(selection)
        val effective = subtract(includes, excludes)
        val joined = effective.joinToString("\n")
        return when (val parsed = ByedpiHostlist.parse(joined)) {
            is HostlistResult.Rejected -> CompileResult.Rejected(
                listOf(
                    DomainSetError.Entry(
                        DomainEntryError("", DomainEntryKind.INVALID_HOSTNAME, parsed.reason),
                    ),
                ),
            )
            is HostlistResult.Accepted -> CompileResult.Compiled(
                RuntimeScope(parsed.hostlist, hashOf(selection), effective, excludes),
            )
        }
    }

    fun computeDiff(previous: DomainSetSelection, rawCustom: List<String>): ImportDiff {
        val previousValid = previous.customDomains.mapNotNull { normalizedOrNull(it) }.distinct().sorted()
        val invalid = mutableListOf<DomainEntryError>()
        val nextValid = linkedSetOf<String>()
        rawCustom.forEach { raw ->
            when (val result = normalize(raw)) {
                is NormalizeResult.Normalized -> nextValid += result.domain
                is NormalizeResult.Rejected -> invalid += result.error
            }
        }
        val next = nextValid.sorted()
        return ImportDiff(
            added = next.filter { it !in previousValid },
            removed = previousValid.filter { it !in next },
            invalid = invalid,
        )
    }

    fun save(selection: DomainSetSelection): DomainSetSaveResult {
        // Q62: пустой список групп недостижим через легальный UI (выключенные
        // группы остаются в списке с enabled=false) — всегда следствие
        // неинициализированного черновика, отказываем на входе.
        if (selection.groups.isEmpty()) {
            return DomainSetSaveResult.Rejected(listOf(DomainSetError.EmptyGroups))
        }
        val errors = validate(selection)
        if (errors.isNotEmpty()) return DomainSetSaveResult.Rejected(errors)
        val payload = JSONObject()
            .put("schemaVersion", SCHEMA_VERSION)
            .put("hash", hashOf(selection))
            .put(
                "groups",
                JSONArray().also { array ->
                    selection.groups.forEach { group ->
                        array.put(
                            JSONObject()
                                .put("id", group.id)
                                .put("name", group.name)
                                .put("enabled", group.enabled)
                                .put("includeDomains", JSONArray(group.includeDomains))
                                .put("excludeDomains", JSONArray(group.excludeDomains))
                                .put("probeTargets", JSONArray(group.probeTargets))
                                .put("controlDomains", JSONArray(group.controlDomains)),
                        )
                    }
                },
            )
            .put("customDomains", JSONArray(selection.customDomains))
            .toString()
        return try {
            persistence.write(payload)
            DomainSetSaveResult.Saved
        } catch (error: Exception) {
            DomainSetSaveResult.Failed(error.message ?: "domain-set persistence write failed")
        }
    }

    fun load(): DomainSetRead {
        return when (val raw = persistence.read()) {
        DomainSetPersistenceRead.Missing -> DomainSetRead.Absent
        DomainSetPersistenceRead.Oversize -> DomainSetRead.Corrupt
        is DomainSetPersistenceRead.Text -> try {
            val json = JSONObject(raw.value)
            if (json.getInt("schemaVersion") != SCHEMA_VERSION) {
                DomainSetRead.Corrupt
            } else {
                val groupsArray = json.getJSONArray("groups")
                val groups = (0 until groupsArray.length()).map { index ->
                    val group = groupsArray.getJSONObject(index)
                    DomainGroup(
                        id = group.getString("id"),
                        name = group.getString("name"),
                        enabled = group.getBoolean("enabled"),
                        includeDomains = group.getJSONArray("includeDomains").toStringList(),
                        excludeDomains = group.getJSONArray("excludeDomains").toStringList(),
                        probeTargets = group.getJSONArray("probeTargets").toStringList(),
                        controlDomains = group.getJSONArray("controlDomains").toStringList(),
                    )
                }
                if (groups.isEmpty()) {
                    // Q62: groups=[] с самопоследовательным хешем — следствие автосейва
                    // неинициализированного черновика; лечим как Corrupt, чтобы
                    // вернулись built-in группы, а не «валидный» пустой список.
                    return DomainSetRead.Corrupt
                }
                val custom = json.getJSONArray("customDomains").toStringList()
                val storedHash = json.getString("hash")
                val selection = DomainSetSelection(SCHEMA_VERSION, groups, custom, storedHash)
                if (storedHash != hashOf(selection)) {
                    DomainSetRead.Corrupt
                } else {
                    DomainSetRead.Valid(selection)
                }
            }
        } catch (_: Exception) {
            DomainSetRead.Corrupt
        }
        }
    }

    /** Typed compose: validation/hostlist/native-limit failures never escape as raw require(). */
    fun compose(selection: DomainSetSelection, preset: ByeDpiPreset): ComposeResult {
        val compiled = when (val result = compile(selection)) {
            is CompileResult.Rejected -> return ComposeResult.Rejected(ComposeError.Validation(result.errors))
            is CompileResult.Compiled -> result
        }
        val configuration = ByedpiConfiguration(preset, compiled.scope.hostlist)
        val argv = try {
            configuration.toNativeArgv()
        } catch (error: IllegalArgumentException) {
            return ComposeResult.Rejected(
                ComposeError.NativeTransportExceeded(error.message ?: "native transport limit exceeded"),
            )
        }
        lastGood = configuration
        return ComposeResult.Composed(configuration, argv)
    }

    private fun entryErrors(selection: DomainSetSelection): List<DomainSetError> = buildList {
        selection.groups.forEach { group ->
            (group.includeDomains + group.excludeDomains).forEach { raw ->
                if (normalize(raw) is NormalizeResult.Rejected) {
                    add(DomainSetError.Entry((normalize(raw) as NormalizeResult.Rejected).error))
                }
            }
        }
        selection.customDomains.forEach { raw ->
            if (normalize(raw) is NormalizeResult.Rejected) {
                add(DomainSetError.Entry((normalize(raw) as NormalizeResult.Rejected).error))
            }
        }
    }

    private fun suffixErrors(selection: DomainSetSelection): List<DomainSetError> {
        val includes = enabledIncludes(selection)
        return enabledExcludes(selection).mapNotNull { exclude ->
            val coveredBy = includes.firstOrNull { include ->
                exclude == include || exclude.endsWith(".$include")
            } ?: return@mapNotNull null
            DomainSetError.SuffixCoveredExclude(
                exclude = exclude,
                coveredBy = coveredBy,
                message = "Исключение «$exclude» покрывается включённым доменом «$coveredBy»: " +
                    "суффиксное совпадение движка и свёртка родителей делают исключение неисполнимым",
            )
        }
    }

    private fun capacityErrors(selection: DomainSetSelection): List<DomainSetError> {
        val effective = subtract(enabledIncludes(selection), enabledExcludes(selection))
        if (effective.size > ByedpiHostlist.MAX_ENTRIES) {
            return listOf(
                DomainSetError.Capacity(
                    DomainEntryKind.TOO_MANY_ENTRIES,
                    "Слишком много доменов: ${effective.size}, максимум ${ByedpiHostlist.MAX_ENTRIES}",
                ),
            )
        }
        val joinedLength = effective.joinToString("\n").length
        if (joinedLength > ByedpiHostlist.MAX_INPUT_CHARS) {
            return listOf(
                DomainSetError.Capacity(
                    DomainEntryKind.INPUT_TOO_LONG,
                    "Суммарная длина доменов $joinedLength символов превышает ${ByedpiHostlist.MAX_INPUT_CHARS}",
                ),
            )
        }
        return emptyList()
    }

    private fun enabledIncludes(selection: DomainSetSelection): List<String> = buildList {
        selection.groups.filter { it.enabled }.forEach { group ->
            group.includeDomains.forEach { raw -> normalizedOrNull(raw)?.let { add(it) } }
        }
        selection.customDomains.forEach { raw -> normalizedOrNull(raw)?.let { add(it) } }
    }

    private fun enabledExcludes(selection: DomainSetSelection): List<String> = buildList {
        selection.groups.filter { it.enabled }.forEach { group ->
            group.excludeDomains.forEach { raw -> normalizedOrNull(raw)?.let { add(it) } }
        }
    }

    private fun subtract(includes: List<String>, excludes: List<String>): List<String> =
        includes.distinct()
            .filter { include -> excludes.none { exclude -> include == exclude || include.endsWith(".$exclude") } }
            .sorted()

    private fun JSONArray.toStringList(): List<String> = (0 until length()).map { getString(it) }

    private fun normalizedOrNull(raw: String): String? =
        (normalize(raw) as? NormalizeResult.Normalized)?.domain

    private fun hashOf(selection: DomainSetSelection): String =
        hashOf(selection.schemaVersion, selection.groups, selection.customDomains)

    companion object {
        val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")
        val IPV6_HEX = Regex("""^[0-9a-fA-F:]+$""")
        val HEX_LIKE = Regex("""(?i)0x[0-9a-f]+""")

        const val SCHEMA_VERSION = 1

        fun reject(raw: String, kind: DomainEntryKind, message: String): NormalizeResult.Rejected =
            NormalizeResult.Rejected(DomainEntryError(raw, kind, message))

        fun normalize(raw: String): NormalizeResult {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return reject(raw, DomainEntryKind.EMPTY, "Пустая запись домена")
            if (trimmed.any { it.isWhitespace() }) {
                return reject(raw, DomainEntryKind.INVALID_HOSTNAME, "Некорректный домен: $trimmed")
            }
            if (trimmed.contains('*')) {
                return reject(raw, DomainEntryKind.WILDCARD, "Подстановочные знаки не поддерживаются: $trimmed")
            }
            if (trimmed.contains('/')) {
                return if (IPV4.matches(trimmed.substringBefore('/'))) {
                    reject(raw, DomainEntryKind.CIDR, "CIDR-сети не поддерживаются: $trimmed")
                } else {
                    reject(raw, DomainEntryKind.URL, "URL и пути не поддерживаются: $trimmed")
                }
            }
            if (trimmed.contains("://") || trimmed.contains('?') || trimmed.contains('#')) {
                return reject(raw, DomainEntryKind.URL, "URL и пути не поддерживаются: $trimmed")
            }
            if (trimmed.contains(':')) {
                return if (IPV6_HEX.matches(trimmed)) {
                    reject(raw, DomainEntryKind.IP_ADDRESS, "IP-адреса не поддерживаются: $trimmed")
                } else {
                    reject(raw, DomainEntryKind.INVALID_HOSTNAME, "Некорректный домен: $trimmed")
                }
            }
            if (IPV4.matches(trimmed)) {
                return reject(raw, DomainEntryKind.IP_ADDRESS, "IP-адреса не поддерживаются: $trimmed")
            }
            val candidate = trimmed.trimEnd('.')
            if (candidate.isEmpty()) {
                return reject(raw, DomainEntryKind.INVALID_HOSTNAME, "Некорректный домен: $trimmed")
            }
            val ascii = try {
                IDN.toASCII(candidate, IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
            } catch (_: IllegalArgumentException) {
                return reject(raw, DomainEntryKind.INVALID_HOSTNAME, "Некорректный домен: $trimmed")
            }
            if (!isValidHostname(ascii)) {
                return reject(raw, DomainEntryKind.INVALID_HOSTNAME, "Некорректный домен: $trimmed")
            }
            return NormalizeResult.Normalized(ascii)
        }

        fun isValidHostname(ascii: String): Boolean {
            if (ascii.length !in 1..253) return false
            val labels = ascii.split('.')
            if (labels.size < 2) return false
            if (labels.any { label ->
                    label.length !in 1..63 ||
                        !label.first().isLetterOrDigit() ||
                        !label.last().isLetterOrDigit() ||
                        label.any { character ->
                            character !in 'a'..'z' && character !in '0'..'9' && character != '-'
                        }
                }
            ) return false
            if (labels.size <= 4 && labels.all { label ->
                    label.all(Char::isDigit) || label.matches(HEX_LIKE)
                }
            ) return false
            return true
        }

        fun selectionOf(
            groups: List<DomainGroup>,
            customDomains: List<String> = emptyList(),
        ): DomainSetSelection = DomainSetSelection(
            schemaVersion = SCHEMA_VERSION,
            groups = groups,
            customDomains = customDomains,
            activeDomainSetHash = hashOf(SCHEMA_VERSION, groups, customDomains),
        )

        fun hashOf(schemaVersion: Int, groups: List<DomainGroup>, customDomains: List<String>): String {
            val canonical = buildString {
                append(schemaVersion).append('\n')
                groups.sortedBy { it.id }.forEach { group ->
                    append(group.id).append('|').append(group.enabled).append('|')
                    append(
                        group.includeDomains.mapNotNull { raw ->
                            (normalize(raw) as? NormalizeResult.Normalized)?.domain
                        }.distinct().sorted().joinToString(","),
                    ).append('|')
                    append(
                        group.excludeDomains.mapNotNull { raw ->
                            (normalize(raw) as? NormalizeResult.Normalized)?.domain
                        }.distinct().sorted().joinToString(","),
                    ).append('\n')
                }
                append("custom|")
                append(
                    customDomains.mapNotNull { raw ->
                        (normalize(raw) as? NormalizeResult.Normalized)?.domain
                    }.distinct().sorted().joinToString(","),
                )
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(StandardCharsets.UTF_8))
            return digest.joinToString("") { byte -> "%02x".format(byte) }
        }
    }
}

/**
 * Built-in checkbox groups, curated from `v2fly/domain-list-community` data files
 * (plain/domain suffix entries only — no regexp/full:/include:/@keyword lines) and the
 * `opencck` baseline (`solarezz/opencck-geosite` geosite-merged.dat) for General.
 * Country-TLD YouTube variants were dropped; `one.one.one` from the baseline was
 * corrected to the real Cloudflare resolver domain `one.one.one.one`. All groups ship
 * disabled: an empty selection keeps the pre-I05 behaviour (all traffic desynced).
 */
internal object DomainSetDefaults {
    fun groups(): List<DomainGroup> = listOf(
        DomainGroup(
            id = "youtube",
            name = "YouTube",
            enabled = false,
            includeDomains = YOUTUBE,
            probeTargets = listOf("www.youtube.com"),
            controlDomains = listOf("example.com"),
        ),
        DomainGroup(
            id = "instagram",
            name = "Instagram",
            enabled = false,
            includeDomains = INSTAGRAM,
            probeTargets = listOf("www.instagram.com"),
            controlDomains = listOf("example.com"),
        ),
        DomainGroup(
            id = "discord",
            name = "Discord",
            enabled = false,
            includeDomains = DISCORD,
            probeTargets = listOf("discord.com"),
            controlDomains = listOf("example.com"),
        ),
        DomainGroup(
            id = "cloudflare",
            name = "Cloudflare",
            enabled = false,
            includeDomains = CLOUDFLARE,
            probeTargets = listOf("cloudflare.com"),
            controlDomains = listOf("example.com"),
        ),
        DomainGroup(
            id = "general",
            name = "General",
            enabled = false,
            includeDomains = GENERAL,
            probeTargets = listOf("medium.com"),
            controlDomains = listOf("example.com"),
        ),
    )

    private val YOUTUBE = listOf(
        "youtube.com",
        "youtu.be",
        "googlevideo.com",
        "ytimg.com",
        "ggpht.com",
        "ggpht.cn",
        "youtube-nocookie.com",
        "youtube-ui.l.google.com",
        "wide-youtube.l.google.com",
        "withyoutube.com",
        "youtube.googleapis.com",
        "youtubei.googleapis.com",
        "youtubekids.com",
        "youtubegaming.com",
        "youtubemobilesupport.com",
        "ads.youtube.com",
        "yt.be",
    )

    private val INSTAGRAM = listOf(
        "instagram.com",
        "cdninstagram.com",
        "ig.me",
        "igcdn.com",
        "igtv.com",
        "igsonar.com",
        "instagram-press.com",
        "instagram-press.net",
        "instagram-brand.com",
        "instagram-engineering.com",
    )

    private val DISCORD = listOf(
        "dis.gd",
        "discord.co",
        "discord.com",
        "discord.design",
        "discord.dev",
        "discord.gg",
        "discord.gift",
        "discord.gifts",
        "discord.media",
        "discord.new",
        "discord.store",
        "discord.tools",
        "discord-activities.com",
        "discordactivities.com",
        "discordapp.com",
        "discordapp.net",
        "discordcdn.com",
        "discordmerch.com",
        "discordpartygames.com",
        "discordsays.com",
        "discordstatus.com",
        "discordapp.io",
        "airhorn.solutions",
        "airhornbot.com",
        "bigbeans.solutions",
        "watchanimeattheoffice.com",
    )

    private val CLOUDFLARE = listOf(
        "argotunnel.com",
        "browser.run",
        "cfargotunnel.com",
        "cfdata.org",
        "cfl.re",
        "cloudflare-dns.com",
        "cloudflare-ech.com",
        "cloudflare-esni.com",
        "cloudflare-gateway.com",
        "cloudflare-quic.com",
        "cloudflare-terms-of-service-abuse.com",
        "cloudflare.app",
        "cloudflare.com",
        "cloudflare.dev",
        "cloudflare.net",
        "cloudflare.pay",
        "cloudflare.tv",
        "cloudflareaccess.com",
        "cloudflareapps.com",
        "cloudflarebolt.com",
        "cloudflarebrowser.com",
        "cloudflarechallenge.com",
        "cloudflareclient.com",
        "cloudflarecp.com",
        "cloudflareinsights.com",
        "cloudflareok.com",
        "cloudflarepartners.com",
        "cloudflareportal.com",
        "cloudflarepreview.com",
        "cloudflareregistrar.com",
        "cloudflareresearch.com",
        "cloudflareresolve.com",
        "cloudflaressl.com",
        "cloudflarestatus.com",
        "cloudflarestorage.com",
        "cloudflarestream.com",
        "cloudflaresupport.com",
        "cloudflaretest.com",
        "cloudflarewarp.com",
        "cloudflareworkers.com",
        "encryptedsni.com",
        "every1dns.net",
        "foundationdns.com",
        "foundationdns.net",
        "foundationdns.org",
        "imagedelivery.net",
        "isbgpsafeyet.com",
        "one.one.one.one",
        "pacloudflare.com",
        "pages.dev",
        "r2.dev",
        "trycloudflare.com",
        "videodelivery.net",
        "warp.plus",
        "workers.dev",
    )

    private val GENERAL = listOf(
        "twitter.com",
        "x.com",
        "t.co",
        "reddit.com",
        "medium.com",
        "patreon.com",
        "linktr.ee",
        "notion.so",
        "slack.com",
        "mega.nz",
        "1drv.com",
        "1drv.ms",
        "github.com",
        "npmjs.com",
        "spotify.com",
        "soundcloud.com",
        "bbc.co.uk",
        "dw.com",
        "openai.com",
        "chatgpt.com",
        "anthropic.com",
        "claude.ai",
        "4pda.to",
        "canva.com",
        "itch.io",
        "rutracker.org",
        "rutor.info",
        "kinozal.tv",
        "1337x.to",
    )
}

/**
 * CT-I07-16.9 (INV9.13, adversarial CZ-05): the domain draft reaches disk only once the switch
 * owner admitted the recomposed target. Persisting before admission (and moving the autosave
 * diff base with it) made the saved list differ from the effective one whenever the owner
 * answered Busy — the user saw "saved" domains the bypass never applied.
 */
internal object DomainSaveAdmission {
    fun persist(admitted: Boolean): Boolean = admitted
}
