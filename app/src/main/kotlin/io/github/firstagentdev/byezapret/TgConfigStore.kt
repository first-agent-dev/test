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

    /** The storage could not be read; neither absence nor corruption may be inferred. */
    UNREADABLE,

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

    /** The stored bytes could not be read; no config was selected or changed. */
    READ_FAILED,

    /**
     * rc16 (D-rc16-2, owner decision 2026-12-27): the value could not be written back. The run
     * continues with the config it has - and the owner is told, because this secret now lives only in
     * memory and will not survive the next start.
     */
    PERSIST_FAILED,
}

/** The outcome of [TgConfigStore.load]: a state, the config to run when safe, and notices. */
data class TgConfigLoad(
    val state: TgConfigState,
    val config: TgRelayConfig?,
    val notices: List<TgConfigNotice> = emptyList(),
    /** Shape-only explanation for the screen and logcat (enum names and numbers, never a secret). */
    val detail: String? = null,
    /**
     * False when no durable value was confirmed. A write failure may still return the in-memory
     * config under the rc16 owner decision; an unreadable store returns no config at all.
     */
    val persisted: Boolean = true,
) {
    val canStartRelay: Boolean get() = config != null
    /** A Telegram handoff requires both a config and durable bytes; an ephemeral run may continue with a warning. */
    val canHandoff: Boolean get() = config != null && persisted
}

/**
 * CZ-23 + rc13 + rc14 + rc15: the TG config with exactly one value, one file and one owner.
 *
 * The question this class answers is not "where to keep a file" but "how can an old secret be
 * impossible". rc14 answered it with two locations and a revision, and the cross-audit found the hole:
 * with two files, "the highest *decodable* revision wins" still returns an older value whenever the
 * newest bytes are damaged. rc15 removes the question instead of answering it:
 *
 * 1. **One storage.** The store reads and writes exactly one file ([TgConfigStorage]); the other file
 *    is deleted by the one-time move in [TgConfigHolder]. Nothing to compare means nothing to get
 *    wrong, and a damaged file cannot resurrect what the other file still remembered.
 * 2. **A value is returned only if it decodes.** Never a fallback, never a repair: bytes that exist
 *    but do not decode are a lost config, and a lost config is a rotation. An I/O error is instead
 *    `UNREADABLE`: no config is returned and no secret is minted.
 * 3. **Rotation moves the listener.** When there was something on disk and it cannot be decoded, the new
 *    secret also comes with a different port ([rotatedPort]). A client that still holds the old key
 *    knocks on a port nobody listens on and gets a closed socket - it never reaches the handshake.
 *    A first run (nothing on disk at all) keeps the documented default port.
 *
 * A legacy `fakeTlsDomain` is dropped with a notice (CZ-20); another schema version stops the load
 * without touching the secret.
 */
class TgConfigStore(
    private val storage: TgConfigStorage,
    private val generateSecret: () -> String = TgRelayConfigCodec::generateSecretHex,
    private val defaultPort: Int = TgRelayConfig.DEFAULT_PORT,
    /** `anchor` or `local` - reported by the journal so a device difference is never silent. */
    val storeKind: String = STORE_LOCAL,
) {
    private val lock = Any()

    /** The highest revision this instance has seen or written; saves only ever go up from here. */
    private var knownRev: Int = 0

    /** The revision of the value that is currently stored (0 when there is none). */
    fun revision(): Int = synchronized(lock) { knownRev }

    fun load(): TgConfigLoad = synchronized(lock) {
        val onDiskRead = runCatching { storage.read() }
        if (onDiskRead.isFailure) {
            // An I/O error is not an empty file. In particular, do not mint a secret or hand off an
            // ephemeral config while the last good value may still be on disk.
            return TgConfigLoad(
                state = TgConfigState.UNREADABLE,
                config = null,
                notices = listOf(TgConfigNotice.READ_FAILED),
                detail = "storage read failed",
                persisted = false,
            )
        }
        val raw = onDiskRead.getOrNull()
        val hadBytes = !raw.isNullOrBlank()
        val entry = TgConfigEnvelope.decode(raw)
        val validation = entry?.rawConfig?.let { TgRelayConfigCodec.decode(it) }
        val config = (validation as? TgConfigValidation.Accepted)?.config

        if (config != null) {
            val rev = entry!!.rev
            knownRev = maxOf(knownRev, rev)
            val notices = mutableListOf<TgConfigNotice>()
            // CZ-20: the legacy field is dropped by rewriting the config once, so the notice is shown
            // once and the next load has nothing left to report. A bare rc13 config is upgraded to the
            // enveloped form in the same write - the bytes move, never the secret.
            var persisted = true
            if (validation.droppedFakeTlsDomain != null) {
                persisted = save(config)
                notices += TgConfigNotice.FAKE_TLS_DROPPED
            } else if (entry.rev < 1) {
                persisted = save(config)
            }
            if (!persisted) notices += TgConfigNotice.PERSIST_FAILED
            return TgConfigLoad(TgConfigState.LOADED, config, notices, persisted = persisted)
        }

        if (validation is TgConfigValidation.OldSchema) {
            return TgConfigLoad(
                state = TgConfigState.OLD_SCHEMA,
                config = null,
                notices = listOf(TgConfigNotice.OLD_SCHEMA),
                detail = "schemaVersion=${validation.version}",
            )
        }

        // Nothing decodes. Bytes that exist but cannot be decoded are a lost config - and a lost
        // config rotates the secret *and* the port. An empty storage is a first run and keeps the
        // default; an I/O failure returned above is never treated as either case.
        val rejected = validation as? TgConfigValidation.Rejected
        return if (hadBytes) {
            createFresh(
                state = TgConfigState.CORRUPT,
                notices = listOf(TgConfigNotice.SECRET_REGENERATED),
                detail = rejected?.reason ?: "unreadable storage",
                rotated = true,
            )
        } else {
            createFresh(TgConfigState.CREATED, rotated = false)
        }
    }

    /**
     * The stored config as it is, or null: no state, **no side effect**. Callers that only need to
     * read a value (censoring a crash message, the diagnostics screen, the service's authorisation)
     * must not mint a secret by looking, and must not be a second owner either.
     *
     * A storage I/O failure is deliberately not converted to null: null means confirmed absence (or
     * bytes that are not a usable config), whereas an unreadable store must remain distinguishable
     * to callers making an authorisation or persistence decision. Android callers that only need a
     * best-effort hint may catch the failure; the relay's start/restore paths do so and therefore
     * refuse to run rather than treating an uncertain read as an empty store.
     */
    fun peek(): TgRelayConfig? = synchronized(lock) {
        // Do not runCatching this read. In particular, a transient failure must not become a
        // confirmed-empty result which a caller could use to authorise a new secret.
        val entry = TgConfigEnvelope.decode(storage.read()) ?: return null
        (TgRelayConfigCodec.decode(entry.rawConfig) as? TgConfigValidation.Accepted)?.config?.also {
            knownRev = maxOf(knownRev, entry.rev)
        }
    }

    /**
     * Writes the config at the next revision to the one storage - and nothing else.
     *
     * The revision is read back from the storage before it is raised, so monotonicity does not depend
     * on which instance does the write: a second store in the same process (or a fresh one after a
     * restart) must not lower the counter and make an older value look current again. After writing,
     * the revision and decoded config are read back before the save is reported as successful.
     */
    /**
     * rc16 (D-rc16-2, owner decision): a write failure is **reported, not swallowed and not fatal**.
     * The revision is raised only when the bytes actually landed, and the caller learns the outcome so
     * the run can continue with an honest notice instead of dying with an IOException on a UI path.
     */
    fun save(config: TgRelayConfig): Boolean = synchronized(lock) {
        val onDiskRead = runCatching { storage.read() }
        // An unreadable file is not an empty file: choosing revision 0 could overwrite the last
        // good value instead of reporting that this save did not happen.
        if (onDiskRead.isFailure) return false
        val onDisk = TgConfigEnvelope.decode(onDiskRead.getOrNull())?.rev ?: 0
        val rev = maxOf(knownRev, onDisk) + 1
        val written = runCatching {
            storage.write(TgConfigEnvelope.encode(rev, TgRelayConfigCodec.encode(config)))
            // A storage may report success without actually replacing its bytes. Confirm the
            // revision and decoded value before calling the save durable; never trust the return
            // shape alone. Formatting differences are irrelevant, but a stale/missing value is not.
            val confirmedEntry = TgConfigEnvelope.decode(storage.read())
            val confirmed = confirmedEntry?.rawConfig?.let { TgRelayConfigCodec.decode(it) }
                as? TgConfigValidation.Accepted
            if (confirmedEntry?.rev != rev || confirmed?.config != config) {
                throw java.io.IOException("tg config: write did not confirm the requested value")
            }
        }.isSuccess
        if (written) knownRev = rev
        written
    }

    /**
     * rc14/rc15: a rotation moves the listener too. The old link is dead either way (its secret no
     * longer opens anything), and with a different port the client that still holds it cannot even
     * reach a socket - it gets a closed port instead of a rejected handshake. Never the default port:
     * that is the one an old link from a first install would point at.
     */
    private fun rotatedPort(rev: Int): Int = defaultPort + 1 + Math.floorMod(rev, PORT_SPREAD)

    private fun createFresh(
        state: TgConfigState,
        notices: List<TgConfigNotice> = emptyList(),
        detail: String? = null,
        rotated: Boolean,
    ): TgConfigLoad {
        val port = if (rotated) rotatedPort(knownRev + 1) else defaultPort
        val validated = TgRelayConfigCodec.validate(port = port, secretHex = generateSecret())
        val fresh = (validated as? TgConfigValidation.Accepted)!!.config
        val persisted = save(fresh)
        val allNotices = if (persisted) notices else notices + TgConfigNotice.PERSIST_FAILED
        return TgConfigLoad(state, fresh, allNotices, detail, persisted = persisted)
    }

    companion object {
        /**
         * How far a rotated port can move from the default. Small on purpose: the port is a detail of
         * a link the owner copies once, not a namespace.
         */
        const val PORT_SPREAD = 40

        /** The durable anchor: outside the app data directory. */
        const val STORE_ANCHOR = "anchor"

        /** The local copy: inside the app data directory, used when the device has no media dir. */
        const val STORE_LOCAL = "local"

        /**
         * rc12's second copy of the secret, in `noBackupFilesDir`. rc13 deleted it and never writes it
         * again; the name stays here because the migration has to name what it removes.
         */
        const val LEGACY_BACKUP_FILE = "tg-config.backup.json"

        /** rc12's damage sidecar next to that copy - also a copy of a secret, also deleted. */
        const val LEGACY_CORRUPT_SUFFIX = ".corrupt"
    }
}

/**
 * RC18-N1: an explicit settings save has two different outcomes. A Boolean alone lets a UI caller
 * accidentally report success and restart after a failed write; the sealed result makes those side
 * effects impossible to confuse.
 */
internal sealed interface TgConfigSave {
    data class Saved(val config: TgRelayConfig) : TgConfigSave

    /** The old value, when it can still be read, is the one the UI must retain. */
    data class PersistFailed(
        val current: TgRelayConfig?,
        /** True when the retained value itself could not be read; null is then not proof of absence. */
        val readFailed: Boolean = false,
    ) : TgConfigSave

    companion object {
        fun save(store: TgConfigStore, updated: TgRelayConfig): TgConfigSave {
            if (store.save(updated)) return Saved(updated)
            val retained = runCatching { store.peek() }
            return PersistFailed(
                current = retained.getOrNull(),
                readFailed = retained.isFailure,
            )
        }
    }
}
