package io.github.firstagentdev.byezapret

/**
 * rc15 (INV16.5): **only the store may authorise a run.**
 *
 * rc14 wrote "the service starts from the store, not from the intent" and then left one branch that
 * contradicted it: `if (stored == null) return fromIntent`. A start intent carries a whole config, so
 * on a device where the storage could not be read - and with a stale activity or an intent that
 * outlived a process death - the relay would listen with a secret that exists nowhere on disk. That is
 * precisely "an old secret is being processed", and the cross-audit of 2026-12-27 was right to call it
 * out.
 *
 * The intent keeps exactly one job: carrying the *refusal* for a config of another schema version
 * ([TgStartupRefusal]). It never supplies the secret. No store, no run - and the reason is said out
 * loud rather than guessed around: a secret that is not persisted would not survive the next restart,
 * so the link the owner was given would stop working anyway.
 */
internal object TgStartConfig {
    /** Null when there is nothing authorised to run. */
    fun resolve(stored: TgRelayConfig?): TgRelayConfig? = stored
}
