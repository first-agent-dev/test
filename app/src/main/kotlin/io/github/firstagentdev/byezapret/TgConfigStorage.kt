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
 * | location | survives | role |
 * |---|---|---|
 * | `Android/media/<pkg>/tg/config.json` | reinstall, update | durable anchor (`getExternalMediaDirs`, no permission) |
 * | `noBackupFilesDir/tg/config.json` | update | fast local copy, dies with the data directory |
 *
 * Neither is "a backup of the other": both carry the same envelope with the same `rev`, the highest
 * revision wins, and the loser is rewritten on the spot. A lower revision is never returned - that is
 * what used to resurrect an old secret.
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
 * rc13: the one-time move from rc12's four owners to the local file.
 *
 * It is additive and ordered so no secret can be lost or resurrected:
 * 1. the local file wins if it already holds something;
 * 2. otherwise the legacy prefs value is adopted **verbatim** (a config of another schema version is
 *    moved as text, so [TgConfigStore] can still refuse to rotate it by name);
 * 3. only after the local file is known to hold the value are the legacy owners removed - the prefs
 *    key and rc12's copy file with its `.corrupt` sidecar.
 *
 * If neither location holds anything there is nothing to adopt and nothing is deleted.
 */
internal class TgConfigMigration(
    private val storage: TgConfigStorage,
    private val readLegacy: () -> String?,
    private val clearLegacy: () -> Unit,
    private val deleteLegacyCopies: () -> Unit,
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
            !current.isNullOrBlank() -> Outcome.SINGLE_ALREADY
            else -> {
                val legacy = runCatching { readLegacy() }.getOrNull()
                if (legacy.isNullOrBlank()) return Outcome.EMPTY
                runCatching { storage.write(legacy) }
                // Re-read instead of trusting the write: a failed write must not cost the legacy copy.
                if (runCatching { storage.read() }.getOrNull().isNullOrBlank()) return Outcome.EMPTY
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
        runCatching {
            val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            TgConfigMigration(
                storage = local,
                readLegacy = { prefs.getString(TG_CONFIG_JSON_KEY, null) },
                clearLegacy = { prefs.edit().remove(TG_CONFIG_JSON_KEY).apply() },
                deleteLegacyCopies = {
                    val copy = File(context.noBackupFilesDir, TgConfigStore.LEGACY_BACKUP_FILE)
                    copy.delete()
                    File(copy.path + TgConfigStore.LEGACY_CORRUPT_SUFFIX).delete()
                },
            ).run()
        }
        return TgConfigStore(local = local, durable = TgConfigFileStorage.durableOf(context))
    }

    /** Test seam: forget the cached instance (JVM witnesses never call [of]). */
    internal fun resetForTests() {
        synchronized(this) { cached = null }
    }
}
