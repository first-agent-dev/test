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

    /**
     * rc14: read from the durable anchor after the local copy was gone - the reinstall case. The
     * secret (and therefore the link that is already in Telegram) is the previous one, not a new one.
     */
    ADOPTED,

    /** Stored config belongs to another schema version: no rotation, no start, owner decides. */
    OLD_SCHEMA,
}

/** What the owner has to be told about this load, once. */
enum class TgConfigNotice {
    SECRET_REGENERATED,
    ADOPTED_FROM_DURABLE,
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
 * CZ-23 + rc13 + rc14: the TG config with exactly one **logical** value and a lifetime that survives
 * a reinstall.
 *
 * The problem this class answers is not "where to keep a file" but "how can an old secret be
 * impossible". Three mechanisms, in order of importance:
 *
 * 1. **A revision, not a preference.** Every location carries `rev` ([TgConfigEnvelope]); the highest
 *    revision is the secret, and that is a fact about the bytes. A lower revision is never returned
 *    and is rewritten on sight, so a stale copy cannot be resurrected by a damaged file.
 * 2. **Two locations that heal.** The local copy (`noBackupFilesDir`) and the durable anchor
 *    (`Android/media/<pkg>`) are compared on every load; the loser is rewritten to the winner's bytes.
 *    After a reinstall only the anchor is left, so the same secret comes back - the link in Telegram
 *    keeps working and no second key is ever minted.
 * 3. **Rotation moves the listener.** A new secret is minted only when nothing decodes at all, and
 *    then the relay also takes a different port ([rotatedPort]). A client that still holds the old key
 *    knocks on a port nobody listens on and gets a closed socket - it can never even reach the reject
 *    path, which is what the owner's "storm must be unreachable" means in practice.
 *
 * A legacy `fakeTlsDomain` is dropped with a notice (CZ-20); another schema version stops the load
 * without touching the secret.
 */
class TgConfigStore(
    private val local: TgConfigStorage,
    private val durable: TgConfigStorage? = null,
    private val generateSecret: () -> String = TgRelayConfigCodec::generateSecretHex,
    private val defaultPort: Int = TgRelayConfig.DEFAULT_PORT,
) {
    private val lock = Any()

    /** The highest revision this instance has seen or written; saves only ever go up from here. */
    private var knownRev: Int = 0

    /** A location and what it currently says. */
    private class Located(
        val storage: TgConfigStorage,
        val rev: Int,
        val entry: TgConfigEnvelope.Entry?,
        val validation: TgConfigValidation?,
    ) {
        val config: TgRelayConfig? get() = (validation as? TgConfigValidation.Accepted)?.config
        val isEmpty: Boolean get() = entry == null
    }

    private fun located(): List<Located> = listOfNotNull(local, durable).map { storage ->
        val entry = TgConfigEnvelope.decode(runCatching { storage.read() }.getOrNull())
        Located(
            storage = storage,
            rev = entry?.rev ?: -1,
            entry = entry,
            validation = entry?.rawConfig?.let { TgRelayConfigCodec.decode(it) },
        )
    }

    fun load(): TgConfigLoad = synchronized(lock) {
        val all = located()
        knownRev = maxOf(knownRev, all.maxOfOrNull { it.rev } ?: 0)

        // The winner is the highest revision that actually decodes. A higher revision that does not
        // decode is still evidence of a previous life - it decides the port, never the secret.
        val accepted = all.filter { it.config != null }.maxByOrNull { it.rev }
        if (accepted != null) {
            val adopted = accepted.storage !== local
            val rev = maxOf(all.maxOf { it.rev }, 1)
            heal(all, winnerRaw = accepted.entry!!.rawConfig.orEmpty(), rev = rev)
            knownRev = maxOf(knownRev, rev)
            val notices = buildList {
                if (adopted) add(TgConfigNotice.ADOPTED_FROM_DURABLE)
                // CZ-20: the legacy field is dropped by rewriting the config once, so the notice is
                // shown exactly once and the next load has nothing left to report.
                if ((accepted.validation as? TgConfigValidation.Accepted)?.droppedFakeTlsDomain != null) {
                    save(accepted.config!!)
                    add(TgConfigNotice.FAKE_TLS_DROPPED)
                }
            }
            return TgConfigLoad(
                state = if (adopted) TgConfigState.ADOPTED else TgConfigState.LOADED,
                config = accepted.config,
                notices = notices,
            )
        }

        val oldSchema = all.filter { it.validation is TgConfigValidation.OldSchema }.maxByOrNull { it.rev }
        if (oldSchema != null) {
            return TgConfigLoad(
                state = TgConfigState.OLD_SCHEMA,
                config = null,
                notices = listOf(TgConfigNotice.OLD_SCHEMA),
                detail = "schemaVersion=${(oldSchema.validation as TgConfigValidation.OldSchema).version}",
            )
        }

        // Nothing decodes. Whether anything at all is on disk decides two things: the state the owner
        // is shown, and whether an old link may be out there (which moves the port).
        val hadHistory = all.any { !it.isEmpty }
        val damaged = all.firstOrNull { !it.isEmpty }?.validation as? TgConfigValidation.Rejected
        return if (damaged != null) {
            createFresh(
                state = TgConfigState.CORRUPT,
                notices = listOf(TgConfigNotice.SECRET_REGENERATED),
                detail = damaged.reason,
                hadHistory = true,
            )
        } else {
            createFresh(TgConfigState.CREATED, hadHistory = hadHistory)
        }
    }

    /**
     * The stored config as it is, or null: no state, **no side effect**. Callers that only need to
     * read a value (censoring a crash message, the diagnostics screen, the service's own guard) must
     * not mint a secret by looking, and must not be a second owner either.
     */
    fun peek(): TgRelayConfig? = synchronized(lock) {
        located().filter { it.config != null }.maxByOrNull { it.rev }?.config
    }

    /** Writes the config to both locations at the next revision - and nothing else. */
    fun save(config: TgRelayConfig) = synchronized(lock) {
        val rev = maxOf(knownRev, located().maxOfOrNull { it.rev } ?: 0) + 1
        val raw = TgConfigEnvelope.encode(rev, TgRelayConfigCodec.encode(config))
        knownRev = rev
        writeAll(raw)
    }

    /**
     * rc14: a rotation moves the listener too. The old link is dead either way (its secret no longer
     * opens anything), and with a different port the client that still holds it cannot even reach a
     * socket - it gets a closed port instead of a rejected handshake. Never the default port: that is
     * the one an old link from a first install would point at.
     */
    private fun rotatedPort(rev: Int): Int = defaultPort + 1 + Math.floorMod(rev, PORT_SPREAD)

    private fun createFresh(
        state: TgConfigState,
        notices: List<TgConfigNotice> = emptyList(),
        detail: String? = null,
        hadHistory: Boolean = false,
    ): TgConfigLoad {
        // A first run keeps the documented default port; anything else means an old link is out
        // there, so the new listener must not answer it.
        val port = if (hadHistory) rotatedPort(knownRev + 1) else defaultPort
        val validated = TgRelayConfigCodec.validate(port = port, secretHex = generateSecret())
        val fresh = (validated as TgConfigValidation.Accepted).config
        save(fresh)
        return TgConfigLoad(state, fresh, notices, detail)
    }

    /**
     * Rewrites every location that is not the winner at the winner's revision. The bytes are always
     * re-encoded, so a location that still holds an rc13 bare config is upgraded in the same pass -
     * after a heal both files are byte-identical and there is exactly one value to disagree about.
     */
    private fun heal(all: List<Located>, winnerRaw: String, rev: Int) {
        if (winnerRaw.isBlank()) return
        val raw = TgConfigEnvelope.encode(rev, winnerRaw)
        for (candidate in all) {
            if (candidate.entry?.rawConfig == winnerRaw && candidate.rev == rev) continue
            runCatching { candidate.storage.write(raw) }
        }
    }

    private fun writeAll(raw: String) {
        // Durable first: if the process dies between the two writes the local copy stays at the old
        // revision, and the next load heals it forward from the durable one.
        durable?.let { runCatching { it.write(raw) } }
        local.write(raw)
    }

    companion object {
        /**
         * How far a rotated port can move from the default. Small on purpose: the port is a detail of
         * a link the owner copies once, not a namespace.
         */
        const val PORT_SPREAD = 40

        /**
         * rc12's second copy of the secret, in `noBackupFilesDir`. rc13 deleted it and never writes it
         * again; the name stays here because the migration has to name what it removes.
         */
        const val LEGACY_BACKUP_FILE = "tg-config.backup.json"

        /** rc12's damage sidecar next to that copy - also a copy of a secret, also deleted. */
        const val LEGACY_CORRUPT_SUFFIX = ".corrupt"
    }
}
