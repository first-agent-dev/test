package io.github.firstagentdev.byezapret

/**
 * CZ-23: what the stored TG config turned out to be. Every case is named instead of collapsing into
 * "we got something unusable", so the owner is told the truth and the secret is not rotated for a
 * reason we could not name.
 */
enum class TgConfigState {
    /** Stored config read as-is: the normal case. */
    LOADED,

    /** Nothing was ever stored: first run, a new secret is expected. */
    CREATED,

    /** Stored config is damaged and nothing was left to restore from: a new secret is issued. */
    CORRUPT,

    /** Stored config belongs to another schema version: no rotation, no start, owner decides. */
    OLD_SCHEMA,
}

/** What the owner has to be told about this load, once. */
enum class TgConfigNotice {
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
 * CZ-23 + rc13: the TG config, read from and written to **one** storage ([TgConfigStorage]).
 *
 * rc13 deleted the backup copy and the restore-before-rotate order it existed for. The copy was a
 * second owner of the secret, and a second owner can disagree: a damaged primary resurrected an
 * *older* secret, the app kept using the newer one, and Telegram kept knocking with the resurrected
 * one - "double ownership" with two links in the wild. The atomic single-file write in
 * [TgConfigFileStorage] answers the failure the copy was there for; what is left is one secret with
 * one owner.
 *
 * Order on load: the stored value -> a new secret, with the state named. A legacy `fakeTlsDomain` is
 * dropped with a notice (CZ-20); another schema version stops the load without touching the secret.
 */
class TgConfigStore(
    private val storage: TgConfigStorage,
    private val generateSecret: () -> String = TgRelayConfigCodec::generateSecretHex,
    private val defaultPort: Int = TgRelayConfig.DEFAULT_PORT,
) {
    fun load(): TgConfigLoad {
        val stored = storage.read()
        return when (val decoded = TgRelayConfigCodec.decode(stored)) {
            is TgConfigValidation.Accepted -> fromStored(decoded)
            is TgConfigValidation.OldSchema -> TgConfigLoad(
                state = TgConfigState.OLD_SCHEMA,
                config = null,
                notices = listOf(TgConfigNotice.OLD_SCHEMA),
                detail = "schemaVersion=${decoded.version}",
            )
            is TgConfigValidation.Rejected -> if (stored.isNullOrBlank()) {
                createFresh(TgConfigState.CREATED)
            } else {
                createFresh(
                    TgConfigState.CORRUPT,
                    notices = listOf(TgConfigNotice.SECRET_REGENERATED),
                    detail = decoded.reason,
                )
            }
        }
    }

    /**
     * The stored config as it is, or null: no state, **no side effect**. Callers that only need to
     * read a value (censoring a crash message, the diagnostics screen) must not mint a secret by
     * looking, and must not be a second owner either - this is still the store's storage.
     */
    fun peek(): TgRelayConfig? = when (val decoded = TgRelayConfigCodec.decode(storage.read())) {
        is TgConfigValidation.Accepted -> decoded.config
        else -> null
    }

    /** Writes the config - and nothing else. rc13: no copy, no sidecar, one owner. */
    fun save(config: TgRelayConfig) {
        storage.write(TgRelayConfigCodec.encode(config))
    }

    private fun fromStored(accepted: TgConfigValidation.Accepted): TgConfigLoad {
        val legacy = accepted.droppedFakeTlsDomain
        if (legacy == null) return TgConfigLoad(TgConfigState.LOADED, accepted.config)
        // Rewrite once without the legacy field, so the notice is shown exactly once.
        save(accepted.config)
        return TgConfigLoad(
            state = TgConfigState.LOADED,
            config = accepted.config,
            notices = listOf(TgConfigNotice.FAKE_TLS_DROPPED),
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

    companion object {
        /**
         * rc12's second copy of the secret, in `noBackupFilesDir`. rc13 deletes it on migration and
         * never writes it again; the name stays here because the migration has to name what it removes.
         */
        const val LEGACY_BACKUP_FILE = "tg-config.backup.json"

        /** rc12's damage sidecar next to that copy - also a copy of a secret, also deleted. */
        const val LEGACY_CORRUPT_SUFFIX = ".corrupt"
    }
}
