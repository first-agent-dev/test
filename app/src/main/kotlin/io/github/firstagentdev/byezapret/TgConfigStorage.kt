package io.github.firstagentdev.byezapret

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * SLICE-I07-23 (INV16 v2) - **SSOT for the TG config: one secret, one owner, one file.**
 *
 * The owner's rule for this contour: the relay accepts and forwards traffic for exactly one MTProto
 * secret; an old secret must be impossible to process, not merely unlikely. What changed in
 * SLICE-I07-23 is the durability answer. The rc13-rc18 design kept a second, durable copy of the
 * secret in `Android/media/<pkg>` so it would survive an uninstall; on the owner's device that
 * survival never materialised, and the two-location dance produced the production defect instead:
 * a reinstall minted a new secret on the old port 1443, so Telegram's stale entry stormed the new
 * listener forever. Preservation across uninstall is therefore **abandoned by owner decision**, and
 * with it every anchor/local/revision-comparison mechanism. What remains:
 *
 * | location | role |
 * |---|---|
 * | `noBackupFilesDir/tg/config.json` | the one and only storage: private, never backed up, dies with the app data directory |
 *
 * A same-signing-key **update** keeps this file for free - that is the preservation users actually
 * experience (APK update from GitHub, later Play Store), and it needs no mechanism at all.
 * An **uninstall** is a first run: a new secret on a freshly minted wide-range port (INV18), so
 * Telegram's leftover entry points at a port nobody listens on. The one-time adoption below exists
 * only so the rc18 -> new update path keeps the owner's current link working with zero user actions:
 * if the private file holds no usable value, the exact legacy value (secret + port + revision) is
 * adopted verbatim, once, and the adopted-from copies are then removed best-effort.
 *
 * **What is verified and what is not:** the code guarantees (a) only the private file is ever read
 * or written by the store, (b) a value is returned only if it decodes, (c) an I/O error is
 * fail-closed (`UNREADABLE`, never a mint), and (d) a fresh mint never lands in the historical
 * 1443-1483 port band. Whether an update preserves the file is a platform property measured on the
 * owner's device by the `config` journal line (`store`, `state`, `rev`, `port`) and the link
 * staying the same; INV16 v2 says so in those words.
 */
interface TgConfigStorage {
    /** Null means confirmed absence; an I/O failure must be allowed to propagate to the caller. */
    fun read(): String?
    fun write(raw: String)
}

/**
 * The on-disk envelope: `{"v":1,"rev":N,"config":{…}}`.
 *
 * The revision is a fact about the single file's history (it only grows, so a save can never make
 * an older value look current). A config written by rc13 and earlier has no envelope; it reads as
 * `rev = 0` and is then rewritten in the enveloped form on load.
 */
internal object TgConfigEnvelope {
    const val VERSION = 1

    /** A parsed envelope; [rawConfig] is the inner config JSON as text, or the bare value for rc13 files. */
    class Entry(val rev: Int, val rawConfig: String?)

    fun encode(rev: Int, configJson: String): String = JSONObject()
        .put("v", VERSION)
        .put("rev", rev)
        .put("config", JSONObject(configJson))
        .toString()

    /** Null when the text is not JSON at all. Never throws. */
    fun decode(raw: String?): Entry? {
        if (raw.isNullOrBlank()) return null
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val inner = root.optJSONObject("config")
        return if (inner != null) {
            Entry(rev = root.optInt("rev", 1), rawConfig = inner.toString())
        } else {
            Entry(rev = 0, rawConfig = raw)
        }
    }
}

/**
 * The one file format. `write` replaces the file atomically - temp file, checked fsync, checked
 * atomic rename - so a reader sees the old content or the new one, never a torn write. A failed sync
 * or replacement leaves the previous config readable; the temp file is never a fallback owner.
 */
class TgConfigFileStorage internal constructor(
    private val file: File,
    private val sync: (File) -> Unit,
    private val replace: (File, File) -> Boolean,
) : TgConfigStorage {
    constructor(file: File) : this(
        file,
        { next -> java.io.FileOutputStream(next, true).use { it.fd.sync() } },
        { next, target ->
            java.nio.file.Files.move(
                next.toPath(),
                target.toPath(),
                java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
            )
            true
        },
    )

    override fun read(): String? = try {
        // Only NoSuchFileException means confirmed absence. Permission, directory and other I/O
        // failures propagate so the store cannot mistake them for a first run.
        java.nio.file.Files.newInputStream(file.toPath()).bufferedReader().use { it.readText() }
    } catch (_: java.nio.file.NoSuchFileException) {
        null
    }

    override fun write(raw: String) {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".tmp")
        try {
            next.writeText(raw)
            // A failed fsync is a failed save. Never rename bytes whose durability check did not run.
            sync(next)
            if (!replace(next, file)) {
                throw java.io.IOException("tg config: cannot replace ${file.name}; previous config retained")
            }
        } catch (failure: Throwable) {
            // The temp file is never a fallback owner. The destination has not been deliberately
            // deleted, so a failed write leaves the last good config readable.
            runCatching { next.delete() }
            throw failure
        }
    }

    companion object {
        /** Directory under the storage root. */
        const val DIR = "tg"
        const val FILE = "config.json"

        /**
         * The one storage (INV16 v2): `noBackupFilesDir/tg/config.json` - inside the app data
         * directory, never backed up, never transferred. A same-key update keeps it; an uninstall
         * removes it, and the fresh mint then draws a wide-range port (INV18).
         */
        fun of(context: Context): TgConfigFileStorage {
            val dir = File(context.noBackupFilesDir, DIR)
            return TgConfigFileStorage(File(dir, FILE))
        }

        /**
         * The rc18-era durable anchor: `Android/media/<pkg>/tg/config.json`.
         *
         * Kept **only** so the one-time adoption can read the legacy value on the rc18 -> new
         * update path (see [TgConfigAdopt]). Nothing writes it any more, and preservation across
         * uninstall through it is abandoned (INV16 v2). `getExternalMediaDirs()` needs no
         * permission; with `createDirectory = false` the read never creates directories. No media
         * roots returns null; a missing directory under an existing root is a storage whose read
         * reports confirmed absence, while other I/O failures propagate to the fail-closed adopter.
         */
        @Suppress("DEPRECATION")
        fun durableOf(context: Context, createDirectory: Boolean = true): TgConfigStorage? {
            val roots = context.getExternalMediaDirs()?.filterNotNull().orEmpty()
            if (roots.isEmpty()) return null
            val root = roots.firstOrNull { it.isDirectory }
                ?: if (createDirectory) {
                    roots.firstOrNull { it.mkdirs() }
                        ?: throw java.io.IOException("tg config: no writable app-specific media directory")
                } else {
                    // A missing media directory is absence of the legacy anchor, not an I/O
                    // failure. Keep its path so read() returns null for NoSuchFileException;
                    // a real read failure must remain visible to the fail-closed adopter.
                    roots.first()
                }
            return TgConfigFileStorage(File(File(root, DIR), FILE))
        }
    }
}

/**
 * True when [raw] is a value this build can actually read: an envelope-wrapped config or a bare rc13
 * config, of this schema version ([TgConfigValidation.Accepted]) or of another one
 * ([TgConfigValidation.OldSchema], which is still a *value* - the store refuses to rotate it and the
 * screen asks the owner). Plain text, half-written JSON and anything else is **not** a value.
 *
 * rc16 (D-rc16-3): the migration used to ask `isNullOrBlank()`, which made garbage count as "already
 * migrated" and let the one real secret be deleted. A file is not a value because it has bytes.
 */
internal object TgConfigText {
    fun isConfigValue(raw: String?): Boolean {
        val entry = TgConfigEnvelope.decode(raw) ?: return false
        val inner = entry.rawConfig ?: return false
        return when (TgRelayConfigCodec.decode(inner)) {
            is TgConfigValidation.Accepted, is TgConfigValidation.OldSchema -> true
            else -> false
        }
    }
}

/**
 * SLICE-I07-23 (INV16 v2): the one-time adoption of the exact legacy value into the private file.
 *
 * Runs once, in [TgConfigHolder.build], before the store exists - never inside `load()`/`peek()`,
 * never on a read-only path. The rules are the INV16 v2 contract:
 *
 * 1. **Private wins.** If the private file already holds a readable value ([TgConfigText]), nothing
 *    is read from legacy and nothing is written - adoption is not a choice between two values.
 * 2. **Adopt only into emptiness or corruption.** Otherwise the legacy value is adopted **verbatim**
 *    (secret + port + revision, exactly as the old build wrote it - an old-schema value stays
 *    recognisable so the store can still refuse it by name) and re-read before the move is believed.
 * 3. **Never on an I/O error.** An unreadable private file, an unreadable legacy source, a failed
 *    write or a mismatched re-read all yield [Outcome.UNREADABLE] and touch nothing: the holder then
 *    hands out a store that cannot mint, because minting beside an uncertain legacy value is exactly
 *    how the two-entries-one-port collision was manufactured.
 *
 * Removing the adopted-from copies is **not** part of this class: the holder runs it best-effort
 * after a confirmed adoption ([TgConfigAdoptSources.cleanupAdopted]). A cleanup failure loses
 * nothing (the private file holds the value) and resurrects nothing (nothing reads the copies while
 * the private file is usable), so unlike the rc15 migration it is not fail-closed.
 */
internal class TgConfigAdopt(
    private val storage: TgConfigStorage,
    private val readLegacy: () -> String?,
) {
    enum class Outcome {
        /** The legacy value was adopted verbatim into the private file (and re-read confirmed). */
        ADOPTED,

        /** The private file already holds a readable value; legacy was not consulted. */
        ALREADY_PRIVATE,

        /** No readable value anywhere: a first run (or a corrupt private file with no legacy). */
        NOTHING,

        /** Something could not be read or confirmed; every owner must remain untouched. */
        UNREADABLE,
    }

    fun run(): Outcome {
        val currentRead = runCatching { storage.read() }
        if (currentRead.isFailure) return Outcome.UNREADABLE
        val current = currentRead.getOrNull()
        if (current != null && !current.isBlank() && TgConfigText.isConfigValue(current)) {
            return Outcome.ALREADY_PRIVATE
        }
        val legacyRead = runCatching { readLegacy() }
        if (legacyRead.isFailure) return Outcome.UNREADABLE
        val legacy = legacyRead.getOrNull()
        if (legacy.isNullOrBlank() || !TgConfigText.isConfigValue(legacy)) return Outcome.NOTHING
        val write = runCatching { storage.write(legacy) }
        if (write.isFailure) return Outcome.UNREADABLE
        // Re-read instead of trusting the write: a failed, partial, or mismatched write must not
        // cost the legacy copy. The re-read must be the exact submitted value and decode; if
        // adoption was attempted but could not be confirmed, this is UNREADABLE, not a first run.
        val movedRead = runCatching { storage.read() }
        if (movedRead.isFailure) return Outcome.UNREADABLE
        val moved = movedRead.getOrNull()
        if (moved == null || moved != legacy || !TgConfigText.isConfigValue(moved)) return Outcome.UNREADABLE
        return Outcome.ADOPTED
    }
}

/** A store used only while the one-time adoption is uncertain. It can never mint or replace. */
private object TgConfigUnreadableStorage : TgConfigStorage {
    override fun read(): String? = throw java.io.IOException("tg config storage is unreadable")
    override fun write(raw: String) {
        throw java.io.IOException("tg config storage is unreadable")
    }
}

private fun unreadableTgConfigStore(): TgConfigStore =
    TgConfigStore(storage = TgConfigUnreadableStorage, storeKind = TgConfigStore.STORE_PRIVATE)

/**
 * Injectable owner operations keep the holder's fail-closed adoption testable without Android.
 *
 * [cleanupAdopted] removes the adopted-from copies (rc12 prefs key, rc12 backup file). It runs only
 * after a confirmed adoption and its failures are ignored by the holder - see [TgConfigAdopt].
 */
internal data class TgConfigAdoptSources(
    val private: TgConfigStorage,
    val readLegacy: () -> String?,
    val cleanupAdopted: () -> Unit = {},
)

/**
 * SLICE-I07-23 (INV16 v2): the process-wide owner. Every reader - activity, service, application,
 * diagnostics - asks for the store here, so "who holds the secret" has one answer and there is no
 * second constructor that could be pointed at a different place. The holder is public only so the
 * separate androidTest compilation can install/reset its explicit test hooks; runtime owner
 * selection and read-only lookup remain internal to the app module.
 *
 * Building the store runs the one-time adoption ([TgConfigAdopt]) exactly once per process: on the
 * rc18 -> new update the private file is still empty, so the owner's current secret/port/revision
 * is adopted verbatim and the relay keeps the existing link with zero user actions. If the adoption
 * cannot be confirmed the holder returns a store that cannot mint ([TgConfigUnreadableStorage]) -
 * fail-closed, retried on the next process start.
 */
object TgConfigHolder {
    @Volatile private var cached: TgConfigStore? = null

    internal fun of(context: Context): TgConfigStore =
        cached ?: synchronized(this) {
            cached ?: runCatching { build(context.applicationContext) }
                .getOrElse { unreadableTgConfigStore() }
                .also { cached = it }
        }

    /**
     * A genuinely read-only holder lookup. It never runs the one-time adoption, clears prefs,
     * deletes a legacy copy, or creates a config: it reads only the private file. (The relay's
     * start paths go through [of], which adopts first - a peek before any [of] on a just-updated
     * install may therefore still return null until the first load, which is the honest answer to
     * "what does the private file hold right now".)
     */
    internal fun peek(context: Context): TgRelayConfig? {
        cached?.let { return it.peek() }
        val appContext = context.applicationContext
        return synchronized(this) {
            cached?.peek() ?: TgConfigStore(storage = TgConfigFileStorage.of(appContext)).peek()
        }
    }

    /** Test seam proving that a read-only lookup does not invoke adoption callbacks. */
    internal fun peekForTests(sources: TgConfigAdoptSources): TgRelayConfig? =
        TgConfigStore(storage = sources.private).peek()

    private fun build(context: Context): TgConfigStore {
        val private = TgConfigFileStorage.of(context)
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        return selectStore(
            TgConfigAdoptSources(
                private = private,
                readLegacy = {
                    // One-time-adopt sources, read-only and in priority order: rc15's durable
                    // anchor file, then the rc12 prefs value. Only bytes that decode as a config
                    // value count - garbage must never masquerade as an adoptable secret, and a
                    // peek must never create directories (createDirectory = false).
                    // Do not swallow anchor I/O errors: TgConfigAdopt turns them into
                    // UNREADABLE instead of silently falling back to an older prefs secret.
                    // durableOf(..., createDirectory = false) represents a missing anchor as
                    // a storage whose read returns null, so first installs still work.
                    val anchorRaw = TgConfigFileStorage.durableOf(context, createDirectory = false)?.read()
                    anchorRaw?.takeIf { TgConfigText.isConfigValue(it) }
                        ?: prefs.getString(TG_CONFIG_JSON_KEY, null)
                            ?.takeIf { TgConfigText.isConfigValue(it) }
                },
                cleanupAdopted = {
                    // Best-effort removal of the adopted-from copies. Runs only after a confirmed
                    // adoption; failures are ignored (see TgConfigAdoptSources).
                    runCatching { prefs.edit().remove(TG_CONFIG_JSON_KEY).commit() }
                    runCatching {
                        val copy = File(context.noBackupFilesDir, TgConfigStore.LEGACY_BACKUP_FILE)
                        java.nio.file.Files.deleteIfExists(copy.toPath())
                        java.nio.file.Files.deleteIfExists(
                            File(copy.path + TgConfigStore.LEGACY_CORRUPT_SUFFIX).toPath(),
                        )
                    }
                },
            ),
        )
    }

    private fun selectStore(sources: TgConfigAdoptSources): TgConfigStore {
        val outcome = runCatching { TgConfigAdopt(sources.private, sources.readLegacy).run() }
            .getOrDefault(TgConfigAdopt.Outcome.UNREADABLE)
        if (outcome == TgConfigAdopt.Outcome.UNREADABLE) {
            // Adoption could not be confirmed (I/O error, failed or mismatched write): authorising
            // a minting store beside an uncertain legacy value could manufacture the
            // two-entries-one-port collision INV18 exists to prevent. Fail closed; the next
            // process start retries the adoption.
            return unreadableTgConfigStore()
        }
        if (outcome == TgConfigAdopt.Outcome.ADOPTED) {
            // The value now lives in the private file; remove the adopted-from copies best-effort.
            runCatching { sources.cleanupAdopted() }
        }
        return TgConfigStore(storage = sources.private, storeKind = TgConfigStore.STORE_PRIVATE)
    }

    /** Test seam for the complete one-time adoption policy, without an Android Context. */
    internal fun buildForTests(sources: TgConfigAdoptSources): TgConfigStore = selectStore(sources)

    /** Public test hook for the separate androidTest compilation; never used by production callers. */
    fun installForTests(store: TgConfigStore) {
        synchronized(this) { cached = store }
    }

    /** Public test hook for the separate androidTest compilation; forget the cached instance. */
    fun resetForTests() {
        synchronized(this) { cached = null }
    }
}
