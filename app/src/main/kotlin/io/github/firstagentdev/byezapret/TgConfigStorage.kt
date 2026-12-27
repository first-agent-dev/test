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
 * The one file format. `write` replaces the file atomically - temp file, fsync, rename - so a reader
 * sees the old content or the new one, never a torn write.
 */
class TgConfigFileStorage(private val file: File) : TgConfigStorage {
    override fun read(): String? = runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()

    /** Used once, by the migration that moves rc13/rc14's local copy into the anchor. */
    internal fun delete(): Boolean = runCatching {
        File(file.path + ".tmp").delete()
        file.delete()
    }.getOrDefault(false)

    internal val path: String get() = file.path

    override fun write(raw: String) {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".tmp")
        next.writeText(raw)
        // fsync before the rename: a rename that lands while the data is still in the page cache can
        // leave a zero-length file after a power loss.
        runCatching { java.io.FileOutputStream(next, true).use { it.fd.sync() } }
        if (!next.renameTo(file)) {
            file.delete()
            if (!next.renameTo(file)) {
                next.delete()
                throw java.io.IOException("tg config: cannot replace ${file.name}")
            }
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
        fun durableOf(context: Context): TgConfigStorage? = runCatching {
            val roots = context.getExternalMediaDirs()?.filterNotNull().orEmpty()
            val root = roots.firstOrNull { it.isDirectory || it.mkdirs() } ?: return null
            TgConfigFileStorage(File(File(root, DIR), FILE))
        }.getOrNull()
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
 * 3. only after the target is known to hold that value are the legacy owners removed - the prefs key,
 *    the rc12 copy with its `.corrupt` sidecar and (for the rc15 move) the local copy itself.
 *
 * If neither location holds a readable value there is nothing to adopt and nothing is deleted: the
 * bytes stay where they are, [TgConfigStore] sees them and rotates by name instead of silently
 * starting over.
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
    }

    fun run(): Outcome {
        val current = runCatching { storage.read() }.getOrNull()
        val outcome = when {
            // D-rc16-3: only a readable value means "already migrated". Garbage in the target used to
            // be enough to delete the legacy owner - data loss dressed up as a completed migration.
            current != null && !current.isBlank() && isUsable(current) -> Outcome.SINGLE_ALREADY
            else -> {
                val legacy = runCatching { readLegacy() }.getOrNull()
                // Nothing readable to adopt: keep every byte where it is, delete nothing.
                if (legacy.isNullOrBlank() || !isUsable(legacy)) return Outcome.EMPTY
                runCatching { storage.write(legacy) }
                // Re-read instead of trusting the write: a failed or partial write must not cost the
                // legacy copy, so the re-read must decode, not merely be non-blank.
                val moved = runCatching { storage.read() }.getOrNull()
                if (moved == null || !isUsable(moved)) return Outcome.EMPTY
                Outcome.ADOPTED
            }
        }
        runCatching { clearLegacy() }
        runCatching { deleteLegacyCopies() }
        return outcome
    }
}

/**
 * rc14: the process-wide owner. Every reader - activity, service, application, diagnostics - asks for
 * the store here, so "who holds the secret" has one answer and there is no second constructor that
 * could be pointed at a different place.
 */
internal object TgConfigHolder {
    @Volatile private var cached: TgConfigStore? = null

    fun of(context: Context): TgConfigStore =
        cached ?: synchronized(this) { cached ?: build(context.applicationContext).also { cached = it } }

    private fun build(context: Context): TgConfigStore {
        val local = TgConfigFileStorage.of(context)
        val anchor = TgConfigFileStorage.durableOf(context)
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val deleteRc12Copies: () -> Unit = {
            val copy = File(context.noBackupFilesDir, TgConfigStore.LEGACY_BACKUP_FILE)
            copy.delete()
            File(copy.path + TgConfigStore.LEGACY_CORRUPT_SUFFIX).delete()
            Unit
        }
        // rc13 migration: rc12 kept the secret in prefs; move it into the local file, then drop the
        // prefs key and rc12's copy so the old owners stop existing.
        runCatching {
            TgConfigMigration(
                storage = local,
                readLegacy = { prefs.getString(TG_CONFIG_JSON_KEY, null) },
                clearLegacy = { prefs.edit().remove(TG_CONFIG_JSON_KEY).apply() },
                deleteLegacyCopies = deleteRc12Copies,
                isUsable = TgConfigText::isConfigValue,
            ).run()
        }
        if (anchor == null) {
            // No app-specific media directory on this device: the local copy is the only storage.
            // One value, still one owner - it just does not survive a reinstall, and the journal's
            // `config` line says `store:"local"` so that is never a silent difference.
            return TgConfigStore(storage = local, storeKind = TgConfigStore.STORE_LOCAL)
        }
        // rc15 migration: rc13/rc14 kept the secret in the local copy. Move it into the anchor and
        // delete the copy in the same step - the point of the anchor is a reinstall-surviving value,
        // and the point of the deletion is that there is no second file to disagree with it later.
        runCatching {
            TgConfigMigration(
                storage = anchor,
                readLegacy = { local.read() },
                clearLegacy = { local.delete(); Unit },
                deleteLegacyCopies = deleteRc12Copies,
                isUsable = TgConfigText::isConfigValue,
            ).run()
        }
        return TgConfigStore(storage = anchor, storeKind = TgConfigStore.STORE_ANCHOR)
    }

    /** Test seam: forget the cached instance (JVM witnesses never call [of]). */
    internal fun resetForTests() {
        synchronized(this) { cached = null }
    }
}
