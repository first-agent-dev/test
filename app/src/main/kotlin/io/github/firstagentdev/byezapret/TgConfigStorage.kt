package io.github.firstagentdev.byezapret

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * rc13/rc14 - **SSOT for the TG config: one secret, one owner, one logical value.**
 *
 * The owner's rule for this contour: the relay accepts and forwards traffic for exactly one MTProto
 * secret; an old secret must be impossible to process, not merely unlikely. That rules out every
 * second live copy - the rc12 backup file, a `.corrupt` sidecar, a direct read of the prefs key, a
 * stale copy in an activity's intent. What it does *not* rule out is **durability**: the secret has to
 * survive a reinstall, and `uninstall` deletes the whole app data directory, `noBackupFilesDir`
 * included.
 *
 * So the config lives in two places that are kept at one revision:
 *
 * | location | role |
 * |---|---|
 * | `Android/media/<pkg>/tg/config.json` | the anchor: outside the app's data directory, so an uninstall does not reach it |
 * | `noBackupFilesDir/tg/config.json` | the storage on devices that expose no media directory, and the source of the one-time move into the anchor |
 *
 * **One storage is active at a time.** The store never reads two files and never compares them, because
 * "which of two values is current" is exactly the question that resurrects an old secret when the
 * answer is wrong. rc14 compared two locations by revision; rc15 keeps the revision as a fact about a
 * single file and deletes the other copy.
 *
 * **What is verified and what is not:** the code guarantees (a) only one file is ever read or written,
 * (b) a value is returned only if it decodes, (c) anything else - unparsable bytes, a damaged envelope,
 * a config from another schema - never falls back to another value, and a lost config rotates the
 * secret *and* the port. Whether the platform keeps `Android/media/<pkg>` across an uninstall is the
 * one thing this sandbox cannot prove: it is measured on the owner's device by the `config` journal line
 * and the link staying the same, and INV16 says so in those words.
 */
interface TgConfigStorage {
    /** Null means confirmed absence; an I/O failure must be allowed to propagate to the caller. */
    fun read(): String?
    fun write(raw: String)
}

/**
 * The on-disk envelope: `{"v":1,"rev":N,"config":{…}}`.
 *
 * The revision is what makes two locations safe: `rev` only grows, so "the newest value" is a fact
 * about the bytes rather than a guess about which file is more important. A config written by rc13
 * and earlier has no envelope; it reads as `rev = 0`, which loses to any enveloped value and is then
 * rewritten in the new form.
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

    /** Used once, by the migration that moves rc13/rc14's local copy into the anchor. */
    internal fun delete(): Boolean {
        // deleteIfExists distinguishes confirmed absence from a failed delete and propagates
        // permission/I/O errors instead of letting cleanup look successful.
        java.nio.file.Files.deleteIfExists(File(file.path + ".tmp").toPath())
        java.nio.file.Files.deleteIfExists(file.toPath())
        return true
    }

    internal val path: String get() = file.path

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
        /** Directory under the storage root; the same name in both locations. */
        const val DIR = "tg"
        const val FILE = "config.json"

        /** The local copy: never backed up, never transferred, dies with the app's data directory. */
        fun of(context: Context): TgConfigFileStorage {
            val dir = File(context.noBackupFilesDir, DIR)
            return TgConfigFileStorage(File(dir, FILE))
        }

        /**
         * The durable anchor: `Android/media/<pkg>/tg/config.json`.
         *
         * `getExternalMediaDirs()` is the platform's own answer for app-specific media storage - no
         * permission, no `MANAGE_EXTERNAL_STORAGE`, and it is *not* part of cloud or device-transfer
         * backup. Unlike `Android/data/<pkg>` it survives uninstall, which is the only reason the
         * secret can survive a reinstall without a cloud copy. Null when the device exposes no
         * external media directory at all: the store then runs with the local copy only and says so.
         */
        // `getExternalMediaDirs()` is deprecated in API 29 with no replacement that returns this path:
        // the sanctioned alternative is a MediaStore insert, which would put a credential into the
        // user's media index (and therefore into anything that can read media). The directory itself is
        // still served by the platform, needs no permission and is the only app-private* path that
        // survives uninstall - which is exactly what INV16 requires.
        @Suppress("DEPRECATION")
        fun durableOf(context: Context, createDirectory: Boolean = true): TgConfigStorage? {
            val roots = context.getExternalMediaDirs()?.filterNotNull().orEmpty()
            if (roots.isEmpty()) return null
            val root = roots.firstOrNull { it.isDirectory }
                ?: if (createDirectory) roots.firstOrNull { it.mkdirs() } else null
                ?: throw java.io.IOException("tg config: no writable app-specific media directory")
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
 * rc13: the one-time move from rc12's four owners to the single storage - and, since rc15, the move
 * from the local copy to the durable anchor as well.
 *
 * It is additive and ordered so no secret can be lost or resurrected:
 * 1. the target wins if it already holds a **readable** value ([isUsable]); bytes that do not decode
 *    are not a value and must not cost the legacy owner its life;
 * 2. otherwise the legacy value is adopted **verbatim** (a config of another schema version is moved
 *    as text, so [TgConfigStore] can still refuse to rotate it by name) and re-read before the move is
 *    believed;
 * 3. only after the target is known to hold that exact value are the legacy owners removed - the
 *    prefs key, the rc12 copy with its `.corrupt` sidecar and (for the rc15 move) the local copy itself.
 *
 * If neither location holds a readable value there is nothing to adopt and nothing is deleted: the
 * bytes stay where they are, [TgConfigStore] sees them and rotates by name instead of silently
 * starting over. If either read fails, migration returns `UNREADABLE` and preserves every owner;
 * an I/O error is not permission to rotate or delete.
 */
internal class TgConfigMigration(
    private val storage: TgConfigStorage,
    private val readLegacy: () -> String?,
    private val clearLegacy: () -> Unit,
    private val deleteLegacyCopies: () -> Unit,
    private val isUsable: (String) -> Boolean,
) {
    enum class Outcome {
        /** The legacy value was moved into the single storage. */
        ADOPTED,

        /** The single storage already held a value; the legacy owners were removed. */
        SINGLE_ALREADY,

        /** Nothing anywhere: a first run, nothing written, nothing deleted. */
        EMPTY,

        /** The target could not be read; legacy owners and target bytes must remain untouched. */
        UNREADABLE,

        /** The value was readable, but at least one legacy cleanup operation failed. */
        CLEANUP_FAILED,
    }

    fun run(): Outcome {
        val currentRead = runCatching { storage.read() }
        if (currentRead.isFailure) return Outcome.UNREADABLE
        val current = currentRead.getOrNull()
        // Even when the target is already usable, an unreadable legacy owner is not permission to
        // delete it. Read it before deciding whether cleanup is safe.
        val legacyRead = runCatching { readLegacy() }
        if (legacyRead.isFailure) return Outcome.UNREADABLE
        val legacy = legacyRead.getOrNull()
        val outcome = when {
            // D-rc16-3: only a readable value means "already migrated". Garbage in the target used to
            // be enough to delete the legacy owner - data loss dressed up as a completed migration.
            current != null && !current.isBlank() && isUsable(current) -> Outcome.SINGLE_ALREADY
            legacy.isNullOrBlank() || !isUsable(legacy) -> return Outcome.EMPTY
            else -> {
                val write = runCatching { storage.write(legacy) }
                if (write.isFailure) return Outcome.UNREADABLE
                // Re-read instead of trusting the write: a failed, partial, or mismatched write must
                // not cost the legacy copy. The re-read must be the exact submitted value and decode;
                // if adoption was attempted but could not be confirmed, this is UNREADABLE, not an
                // empty first run.
                val movedRead = runCatching { storage.read() }
                if (movedRead.isFailure) return Outcome.UNREADABLE
                val moved = movedRead.getOrNull()
                // Adoption is a move, not a choice between two valid values. A storage that
                // acknowledges a write but leaves different valid bytes must not cost the legacy
                // owner its life; require the exact value that was submitted.
                if (moved == null || moved != legacy || !isUsable(moved)) return Outcome.UNREADABLE
                Outcome.ADOPTED
            }
        }
        val cleanup = runCatching {
            clearLegacy()
            deleteLegacyCopies()
        }
        if (cleanup.isFailure) return Outcome.CLEANUP_FAILED
        return outcome
    }
}

/**
 * rc14: the process-wide owner. Every reader - activity, service, application, diagnostics - asks for
 * the store here, so "who holds the secret" has one answer and there is no second constructor that
 * could be pointed at a different place.
 */
/** A store used only while an owner-selection read/write is uncertain. It can never mint or replace. */
private object TgConfigUnreadableStorage : TgConfigStorage {
    override fun read(): String? = throw java.io.IOException("tg config storage is unreadable")
    override fun write(raw: String) {
        throw java.io.IOException("tg config storage is unreadable")
    }
}

private fun unreadableTgConfigStore(storeKind: String): TgConfigStore =
    TgConfigStore(storage = TgConfigUnreadableStorage, storeKind = storeKind)

/** Injectable owner operations keep the holder's fail-closed selection testable without Android. */
internal data class TgConfigOwnerSources(
    val local: TgConfigStorage,
    val anchor: TgConfigStorage?,
    val readPrefs: () -> String?,
    val clearPrefs: () -> Unit,
    val deleteRc12Copies: () -> Unit,
    val deleteLocal: () -> Boolean,
)

/**
 * rc14: the process-wide owner. Every reader - activity, service, application, diagnostics - asks for
 * the store here, so "who holds the secret" has one answer and there is no second constructor that
 * could be pointed at a different place. The holder is public only so the separate androidTest
 * compilation can install/reset its explicit test hooks; runtime owner selection and read-only
 * lookup remain internal to the app module.
 */
object TgConfigHolder {
    @Volatile private var cached: TgConfigStore? = null

    internal fun of(context: Context): TgConfigStore =
        cached ?: synchronized(this) {
            cached ?: runCatching { build(context.applicationContext) }
                .getOrElse { unreadableTgConfigStore(TgConfigStore.STORE_LOCAL) }
                .also { cached = it }
        }

    /**
     * A genuinely read-only holder lookup. It never runs either migration, clears prefs, deletes a
     * legacy owner, or creates a config. Service authorization uses the explicit store path when
     * it is allowed to perform the one-time owner migration.
     */
    internal fun peek(context: Context): TgRelayConfig? {
        cached?.let { return it.peek() }
        val appContext = context.applicationContext
        return synchronized(this) {
            cached?.peek() ?: run {
                val local = TgConfigFileStorage.of(appContext)
                val anchor = TgConfigFileStorage.durableOf(appContext, createDirectory = false)
                peekStorage(local, anchor)
            }
        }
    }

    private fun peekStorage(local: TgConfigStorage, anchor: TgConfigStorage?): TgRelayConfig? {
        val selected = anchor ?: local
        val kind = if (anchor == null) TgConfigStore.STORE_LOCAL else TgConfigStore.STORE_ANCHOR
        return TgConfigStore(storage = selected, storeKind = kind).peek()
    }

    /** Test seam proving that a read-only lookup does not invoke migration callbacks. */
    internal fun peekForTests(sources: TgConfigOwnerSources): TgRelayConfig? =
        peekStorage(sources.local, sources.anchor)

    private fun build(context: Context): TgConfigStore {
        val local = TgConfigFileStorage.of(context)
        val anchor = try {
            TgConfigFileStorage.durableOf(context)
        } catch (_: Throwable) {
            return unreadableTgConfigStore(TgConfigStore.STORE_ANCHOR)
        }
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val deleteRc12Copies: () -> Unit = {
            val copy = File(context.noBackupFilesDir, TgConfigStore.LEGACY_BACKUP_FILE)
            java.nio.file.Files.deleteIfExists(copy.toPath())
            java.nio.file.Files.deleteIfExists(
                File(copy.path + TgConfigStore.LEGACY_CORRUPT_SUFFIX).toPath(),
            )
        }
        return selectStore(
            TgConfigOwnerSources(
                local = local,
                anchor = anchor,
                readPrefs = { prefs.getString(TG_CONFIG_JSON_KEY, null) },
                clearPrefs = {
                    if (!prefs.edit().remove(TG_CONFIG_JSON_KEY).commit()) {
                        throw java.io.IOException("tg config: could not clear legacy preferences")
                    }
                },
                deleteRc12Copies = deleteRc12Copies,
                deleteLocal = { local.delete() },
            ),
        )
    }

    private fun selectStore(sources: TgConfigOwnerSources): TgConfigStore {
        // rc13 migration: rc12 kept the secret in prefs; move it into the local file, then drop the
        // prefs key and rc12's copy so the old owners stop existing.
        val localMigration = runCatching {
            TgConfigMigration(
                storage = sources.local,
                readLegacy = sources.readPrefs,
                clearLegacy = sources.clearPrefs,
                deleteLegacyCopies = sources.deleteRc12Copies,
                isUsable = TgConfigText::isConfigValue,
            ).run()
        }.getOrDefault(TgConfigMigration.Outcome.UNREADABLE)
        if (localMigration == TgConfigMigration.Outcome.UNREADABLE ||
            localMigration == TgConfigMigration.Outcome.CLEANUP_FAILED
        ) {
            // Do not select a store which could mistake a later successful read for confirmed
            // absence and mint a replacement while the legacy owner is still present. A cleanup
            // failure is uncertain too: stop before another migration or an authorized handoff.
            return unreadableTgConfigStore(TgConfigStore.STORE_LOCAL)
        }
        val anchor = sources.anchor ?: run {
            // No app-specific media directory on this device: the local copy is the only storage.
            return TgConfigStore(storage = sources.local, storeKind = TgConfigStore.STORE_LOCAL)
        }
        // rc15 migration: rc13/rc14 kept the secret in the local copy. An unreadable target,
        // legacy owner, or unconfirmed adoption must not be ignored: selecting the anchor could
        // otherwise create a fresh secret beside the preserved legacy value.
        val anchorMigration = runCatching {
            TgConfigMigration(
                storage = anchor,
                readLegacy = { sources.local.read() },
                clearLegacy = {
                    if (!sources.deleteLocal()) {
                        throw java.io.IOException("tg config: could not remove legacy local copy")
                    }
                },
                deleteLegacyCopies = sources.deleteRc12Copies,
                isUsable = TgConfigText::isConfigValue,
            ).run()
        }.getOrDefault(TgConfigMigration.Outcome.UNREADABLE)
        if (anchorMigration == TgConfigMigration.Outcome.UNREADABLE ||
            anchorMigration == TgConfigMigration.Outcome.CLEANUP_FAILED
        ) {
            // Keep the readable target and every owner whose deletion failed for diagnosis/retry,
            // but do not authorize this process while migration cleanup is uncertain.
            return unreadableTgConfigStore(TgConfigStore.STORE_ANCHOR)
        }
        return TgConfigStore(storage = anchor, storeKind = TgConfigStore.STORE_ANCHOR)
    }

    /** Test seam for the complete two-owner selection policy, without an Android Context. */
    internal fun buildForTests(sources: TgConfigOwnerSources): TgConfigStore = selectStore(sources)

    /** Public test hook for the separate androidTest compilation; never used by production callers. */
    fun installForTests(store: TgConfigStore) {
        synchronized(this) { cached = store }
    }

    /** Public test hook for the separate androidTest compilation; forget the cached instance. */
    fun resetForTests() {
        synchronized(this) { cached = null }
    }
}
