package io.github.firstagentdev.byezapret

import android.content.Context
import java.io.File

/**
 * rc13 - **SSOT for the TG config.** The owner's rule for this contour: one secret, one owner, one
 * place it is read from; nothing may keep a second live copy, and no reader may bypass the store.
 *
 * Before rc13 the secret had four owners and they could disagree: `SharedPreferences` (primary), a
 * `noBackupFilesDir` copy written on every save ([TgConfigStore.LEGACY_BACKUP_FILE]), a `.corrupt`
 * sidecar, and any caller that read the prefs key directly ([ByeZapretApplication],
 * [DiagnosticsActivity]). A stale copy is not a curiosity - it is a resurrectable *old* secret: if the
 * primary is unreadable, the copy is restored, and the owner is then holding a link that Telegram
 * keeps using while the app has moved on to a different one. That is the "double ownership" the owner
 * reported on 2026-12-27, and it is deleted rather than documented.
 *
 * There is exactly one storage now: a single file, written by the store only.
 */
interface TgConfigStorage {
    fun read(): String?
    fun write(raw: String)
}

/**
 * The one file. `write` replaces it atomically - temp file, fsync, rename - so a reader sees the old
 * content or the new one, never a torn write. That atomicity is what makes the deleted backup copy
 * unnecessary: the copy defended against a damaged primary, which the rename protocol cannot produce.
 */
class TgConfigFileStorage(private val file: File) : TgConfigStorage {
    override fun read(): String? = runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull()

    override fun write(raw: String) {
        file.parentFile?.mkdirs()
        val next = File(file.path + ".tmp")
        next.writeText(raw)
        // fsync before the rename: a rename that lands while the data is still in the page cache can
        // leave a zero-length file after a power loss - the one failure a second copy used to answer.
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
        /** Directory under `noBackupFilesDir`; `noBackup*` keeps the secret out of cloud and D2D backup. */
        const val DIR = "tg"
        const val FILE = "config.json"

        fun of(context: Context): TgConfigFileStorage {
            val dir = File(context.noBackupFilesDir, DIR)
            return TgConfigFileStorage(File(dir, FILE))
        }
    }
}

/**
 * rc13: the one-time move from rc12's four owners to rc13's one.
 *
 * It is additive and ordered so no secret can be lost or resurrected:
 * 1. the new file wins if it already holds something;
 * 2. otherwise the legacy prefs value is adopted **verbatim** (a config of another schema version is
 *    moved as text, so [TgConfigStore] can still refuse to rotate it by name);
 * 3. only after the new location is known to hold the value are the legacy owners removed - the prefs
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
 * rc13: the process-wide owner. Every reader - activity, service, application, diagnostics - asks for
 * the store here, so "who holds the secret" has one answer and there is no second constructor that
 * could be pointed at a different place.
 */
internal object TgConfigHolder {
    @Volatile private var cached: TgConfigStore? = null

    fun of(context: Context): TgConfigStore =
        cached ?: synchronized(this) { cached ?: build(context.applicationContext).also { cached = it } }

    private fun build(context: Context): TgConfigStore {
        val storage = TgConfigFileStorage.of(context)
        runCatching {
            val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            TgConfigMigration(
                storage = storage,
                readLegacy = { prefs.getString(TG_CONFIG_JSON_KEY, null) },
                clearLegacy = { prefs.edit().remove(TG_CONFIG_JSON_KEY).apply() },
                deleteLegacyCopies = {
                    val copy = File(context.noBackupFilesDir, TgConfigStore.LEGACY_BACKUP_FILE)
                    copy.delete()
                    File(copy.path + TgConfigStore.LEGACY_CORRUPT_SUFFIX).delete()
                },
            ).run()
        }
        return TgConfigStore(storage)
    }

    /** Test seam: forget the cached instance (JVM witnesses never call [of]). */
    internal fun resetForTests() {
        synchronized(this) { cached = null }
    }
}
