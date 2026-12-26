package io.github.firstagentdev.byezapret

import java.io.File

/**
 * CZ-23: what the stored TG config turned out to be. Every case is named instead of collapsing into
 * "we got something unusable", so the owner is told the truth and the secret is not rotated for a
 * reason we could not name.
 */
enum class TgConfigState {
    /** Stored config read as-is: the normal case. */
    LOADED,

    /** Stored config was unreadable, the local backup copy was: the secret (and the link) survive. */
    RESTORED,

    /** Nothing was ever stored: first run, a new secret is expected. */
    CREATED,

    /** Stored config is damaged and nothing was left to restore from: a new secret is issued. */
    CORRUPT,

    /** Stored config belongs to another schema version: no rotation, no start, owner decides. */
    OLD_SCHEMA,
}

/** What the owner has to be told about this load, once. */
enum class TgConfigNotice {
    RESTORED_FROM_BACKUP,
    SECRET_REGENERATED,
    FAKE_TLS_DROPPED,
    OLD_SCHEMA,
}

/** The outcome of [TgConfigStore.load]: a state, the config to run (unless [TgConfigState.OLD_SCHEMA]) and notices. */
data class TgConfigLoad(
    val state: TgConfigState,
    val config: TgRelayConfig?,
    val notices: List<TgConfigNotice> = emptyList(),
    /** Shape-only explanation for the screen and logcat (enum names and numbers, never a secret). */
    val detail: String? = null,
) {
    val canStartRelay: Boolean get() = config != null
}

/**
 * CZ-23: the TG config with a local backup copy and restore-before-rotate order.
 *
 * Storage is whatever the caller injects (SharedPreferences JSON string in production, a map in
 * tests), so the whole decision table is JVM-provable. The backup copy lives next to the app's
 * private files - a reinstall still loses it, an update or a damaged preference does not.
 *
 * Order on load: stored value -> backup copy -> new secret. A legacy `fakeTlsDomain` is dropped with
 * a notice (CZ-20); another schema version stops the load without touching the secret.
 */
class TgConfigStore(
    private val readStored: () -> String?,
    private val writeStored: (String) -> Unit,
    private val backupFile: File,
    private val generateSecret: () -> String = TgRelayConfigCodec::generateSecretHex,
    private val defaultPort: Int = TgRelayConfig.DEFAULT_PORT,
) {
    fun load(): TgConfigLoad {
        val stored = readStored()
        return when (val decoded = TgRelayConfigCodec.decode(stored)) {
            is TgConfigValidation.Accepted -> fromStored(decoded, stored.orEmpty())
            is TgConfigValidation.OldSchema -> restoreFromBackup()
                ?: TgConfigLoad(
                    state = TgConfigState.OLD_SCHEMA,
                    config = null,
                    notices = listOf(TgConfigNotice.OLD_SCHEMA),
                    detail = "schemaVersion=${decoded.version}",
                )
            is TgConfigValidation.Rejected -> {
                // Keep the damaged text next to the copy for a postmortem - whether or not the copy
                // then saves us, the evidence must not vanish.
                if (!stored.isNullOrBlank()) {
                    runCatching { File(backupFile.path + CORRUPT_SUFFIX).writeText(stored) }
                }
                restoreFromBackup() ?: if (stored.isNullOrBlank()) {
                    createFresh(TgConfigState.CREATED)
                } else {
                    createFresh(TgConfigState.CORRUPT, notices = listOf(TgConfigNotice.SECRET_REGENERATED), detail = decoded.reason)
                }
            }
        }
    }

    /** Writes the config to its primary storage and refreshes the backup copy. */
    fun save(config: TgRelayConfig) {
        val raw = TgRelayConfigCodec.encode(config)
        writeStored(raw)
        writeBackup(raw)
    }

    private fun fromStored(accepted: TgConfigValidation.Accepted, stored: String): TgConfigLoad {
        val legacy = accepted.droppedFakeTlsDomain
        if (legacy == null) {
            ensureBackup(stored)
            return TgConfigLoad(TgConfigState.LOADED, accepted.config)
        }
        // Rewrite once without the legacy field, so the notice is shown exactly once.
        save(accepted.config)
        return TgConfigLoad(
            state = TgConfigState.LOADED,
            config = accepted.config,
            notices = listOf(TgConfigNotice.FAKE_TLS_DROPPED),
        )
    }

    private fun restoreFromBackup(): TgConfigLoad? {
        val raw = runCatching { backupFile.takeIf { it.isFile }?.readText() }.getOrNull() ?: return null
        val decoded = TgRelayConfigCodec.decode(raw)
        if (decoded !is TgConfigValidation.Accepted) return null
        save(decoded.config)
        return TgConfigLoad(
            state = TgConfigState.RESTORED,
            config = decoded.config,
            notices = listOf(TgConfigNotice.RESTORED_FROM_BACKUP),
        )
    }

    private fun createFresh(
        state: TgConfigState,
        notices: List<TgConfigNotice> = emptyList(),
        detail: String? = null,
    ): TgConfigLoad {
        val validated = TgRelayConfigCodec.validate(
            port = defaultPort,
            secretHex = generateSecret(),
        )
        val fresh = (validated as TgConfigValidation.Accepted).config
        save(fresh)
        return TgConfigLoad(state, fresh, notices, detail)
    }

    /** A config that reads fine but has no copy yet gets one: the next load can then restore it. */
    private fun ensureBackup(raw: String) {
        val current = runCatching { backupFile.takeIf { it.isFile }?.readText() }.getOrNull()
        if (current != null && TgRelayConfigCodec.decode(current) is TgConfigValidation.Accepted) return
        writeBackup(raw)
    }

    private fun writeBackup(raw: String) {
        runCatching {
            backupFile.parentFile?.mkdirs()
            val next = File(backupFile.path + ".tmp")
            next.writeText(raw)
            if (!next.renameTo(backupFile)) {
                backupFile.delete()
                if (!next.renameTo(backupFile)) next.delete()
            }
        }
    }

    companion object {
        /** The backup copy inside the app's private files directory; never in a backup-covered place. */
        const val BACKUP_FILE = "tg-config.backup.json"
        const val CORRUPT_SUFFIX = ".corrupt"
    }
}
