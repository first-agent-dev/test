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
 * SLICE-I07-23 (INV16 v2 + INV18): the TG config with exactly one value, one file and one owner.
 *
 * The question this class answers is not "where to keep a file" but "how can an old secret be
 * impossible". The rc13-rc18 design kept a durable anchor copy outside the app data directory so the
 * secret would survive an uninstall; on the owner's device that survival never materialised, and
 * three days of patching it produced the worse defect instead: a reinstall minted a **new secret on
 * the old port 1443**, so Telegram's two saved entries (old secret, new secret) pointed at one
 * listener and the old entry's checker stormed it forever. INV16 v2 therefore demolishes the
 * two-location mechanism:
 *
 * 1. **One private file.** The store reads and writes exactly one file
 *    (`noBackupFilesDir/tg/config.json`, see [TgConfigFileStorage.of]). Same-signing-key updates keep
 *    it for free; preservation across uninstall is explicitly abandoned - an uninstall is a first
 *    run, and the port rule below is what makes that safe.
 * 2. **Fail-closed read.** An I/O error is `UNREADABLE`: no config is returned and no secret is
 *    minted. Bytes that exist but do not decode are `CORRUPT` and rotate; an empty file is
 *    `CREATED`. Neither case falls back to any other value anywhere.
 * 3. **One-time adoption, in the holder, before this store exists.** When the private file holds no
 *    usable value (empty or corrupt - never on an I/O error), [TgConfigHolder] adopts the exact
 *    legacy value (secret + port + revision) from the rc18 anchor/prefs, verbatim and read-back
 *    confirmed. The store itself never sees a second location. See [TgConfigAdopt].
 * 4. **Port belongs to the secret's generation (INV18).** A freshly minted secret (first run or
 *    corruption rotation) also gets a freshly minted port from a wide range disjoint from the
 *    historical 1443-1483 band ([mintPort]), so a reinstall can never collide with an entry an old
 *    build wrote. The old cyclic `1444 + rev % 40` rotation is gone: it recollided by construction.
 *
 * A legacy `fakeTlsDomain` is dropped with a notice (CZ-20); another schema version stops the load
 * without touching the secret.
 */
class TgConfigStore(
    private val storage: TgConfigStorage,
    private val generateSecret: () -> String = TgRelayConfigCodec::generateSecretHex,
    private val pickMintPort: () -> Int = { mintPort() },
    /** `private` - reported by the journal so a device difference is never silent. */
    val storeKind: String = STORE_PRIVATE,
) {
    private val lock = Any()

    /** The highest revision this instance has seen or written; saves only ever go up from here. */
    private var knownRev: Int = 0

    /**
     * Adversarial F5 fix (INV18.1): the revision at which THIS instance minted (and persisted) the
     * current generation, 0 when it minted nothing. A minted port that turns out busy at bind time
     * may be re-picked while - and only while - the store still sits at this revision: any later
     * save (settings edit, rotation, load-upgrade) means the config may already have been handed
     * to Telegram, and moving its port silently would break that link (INV16.9).
     */
    @Volatile
    private var lastMintedRev: Int = 0

    /**
     * The [TgConfigState] of the most recent [load] on this instance, or null before the first one.
     * The journal's `config` line carries it (INV16 v2) so a device difference is never silent; the
     * store is a process-wide singleton ([TgConfigHolder]), so a load by the UI is visible to the
     * service's run line.
     */
    @Volatile
    var lastLoadState: TgConfigState? = null
        private set

    /** The revision of the value that is currently stored (0 when there is none). */
    fun revision(): Int = synchronized(lock) { knownRev }

    fun load(): TgConfigLoad = synchronized(lock) {
        // Publish the state in the same critical section as the read. Assigning after the lock
        // lets two concurrent callers write their states in the opposite order and makes the
        // journal's config line describe an older load.
        loadLocked().also { lastLoadState = it.state }
    }

    private fun loadLocked(): TgConfigLoad {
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
        // config rotates the secret *and* the port. An empty storage is a first run; under INV18 it
        // mints a wide-range port too (never the historical 1443), so a reinstall after uninstall
        // cannot collide with the entry an old build left in Telegram. An I/O failure returned
        // above is never treated as either case. (One-time adoption from the rc18 legacy locations
        // already ran in TgConfigHolder before this store was built - by the time load() sees the
        // file, an adoptable value is in it and this branch is unreachable for it.)
        val rejected = validation as? TgConfigValidation.Rejected
        return if (hadBytes) {
            createFresh(
                state = TgConfigState.CORRUPT,
                notices = listOf(TgConfigNotice.SECRET_REGENERATED),
                detail = rejected?.reason ?: "unreadable storage",
            )
        } else {
            createFresh(TgConfigState.CREATED)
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
     * Adversarial F5 fix (INV18.1): replaces the port of a generation this instance just minted
     * (same secret, freshly minted wide-range port, persisted with read-back) and returns the new
     * config - or null when the generation is no longer untouched-since-mint (someone saved since,
     * the mint never persisted, or this instance minted nothing), in which case the caller must
     * fail honestly rather than shift a loaded config's port.
     */
    fun freshenMintedPort(): TgRelayConfig? = synchronized(lock) {
        if (lastMintedRev <= 0 || lastMintedRev != knownRev) return null
        val current = runCatching { peek() }.getOrNull() ?: return null
        // peek() observes revisions written by another store instance. Re-check after that read:
        // a settings save since this mint must still forbid a silent port move.
        if (lastMintedRev != knownRev) return null
        val refreshed = current.copy(port = pickMintPort())
        if (!save(refreshed)) return null
        lastMintedRev = knownRev
        refreshed
    }

    private fun createFresh(
        state: TgConfigState,
        notices: List<TgConfigNotice> = emptyList(),
        detail: String? = null,
    ): TgConfigLoad {
        val validated = TgRelayConfigCodec.validate(port = pickMintPort(), secretHex = generateSecret())
        val fresh = (validated as? TgConfigValidation.Accepted)!!.config
        val persisted = save(fresh)
        if (persisted) lastMintedRev = knownRev
        val allNotices = if (persisted) notices else notices + TgConfigNotice.PERSIST_FAILED
        return TgConfigLoad(state, fresh, allNotices, detail, persisted = persisted)
    }

    companion object {
        /** The one storage: the private file inside the app data directory (INV16 v2). */
        const val STORE_PRIVATE = "private"

        /**
         * The band old builds wrote ports into (default 1443, rotations 1444..1483). A freshly
         * minted port never comes from here (INV18): Telegram may still hold an entry pointing at
         * one of these ports with a dead secret, and a new listener must not share its address.
         */
        const val HISTORY_MIN = 1443
        const val HISTORY_MAX = 1483

        /** Wide range a cold mint draws from: disjoint from [HISTORY_MIN]..[HISTORY_MAX] by design. */
        const val MINT_MIN = 20_000
        const val MINT_MAX = 59_999

        /**
         * INV18 cold mint: a random port in [MINT_MIN]..[MINT_MAX], never inside the historical
         * 1443-1483 band. The range check is kept explicit even though the ranges are disjoint
         * today, so the contract survives a future range edit. A port that turns out busy at bind
         * time is re-picked by the caller's bind retry (SLICE-I07-23 STEP-23.5), not here.
         */
        fun mintPort(random: kotlin.random.Random = kotlin.random.Random.Default): Int {
            while (true) {
                val port = random.nextInt(MINT_MIN, MINT_MAX + 1)
                if (port !in HISTORY_MIN..HISTORY_MAX) return port
            }
        }

        /**
         * rc12's second copy of the secret, in `noBackupFilesDir`. Nothing reads it any more; the
         * names stay so the one-time adoption cleanup can name what it removes.
         */
        const val LEGACY_BACKUP_FILE = "tg-config.backup.json"

        /** rc12's damage sidecar next to that copy - also a copy of a secret, also removed. */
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
