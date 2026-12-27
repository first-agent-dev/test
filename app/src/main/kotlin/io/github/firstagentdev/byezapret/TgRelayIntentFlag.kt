package io.github.firstagentdev.byezapret

/**
 * L7 (round-2 review): the relay does not come back after the process is killed. `onStartCommand` returns
 * `START_NOT_STICKY` on purpose - a service the system stopped must not restart itself out of nowhere -
 * but that also means a *kill* leaves Telegram without a proxy until the owner opens the app and presses
 * Start again. The 2026-12-27 field journal shows exactly that: `start gen=7` with nothing after it, then
 * `start gen=1 prev_unclean` 27 s later, and no relay in between.
 *
 * The difference between "the user stopped it" and "it died" is a fact only the service knows, so the
 * service owns it: [markActive] when a run is listening, [markStopped] only on an explicit stop. A kill
 * therefore leaves the flag ACTIVE and the next app open can restore what the user had switched on -
 * never something they switched off.
 *
 * Storage is injected; production passes SharedPreferences, tests pass a map.
 */
internal class TgRelayIntentFlag(
    private val read: () -> String?,
    private val write: (String) -> Unit,
) {
    /** A listener is bound: this is what the user asked for. */
    fun markActive() = write(ACTIVE)

    /** The owner (or a config change) asked for a stop: nothing to restore. */
    fun markStopped() = write(STOPPED)

    /** Restore only what was on when the process went away. Unknown/absent reads as "no". */
    fun shouldRestore(): Boolean = read() == ACTIVE

    companion object {
        const val KEY = "tg_relay_intent"
        const val ACTIVE = "active"
        const val STOPPED = "stopped"

        /** Production wiring; the whole decision above stays testable without a Context. */
        fun fromPrefs(prefs: android.content.SharedPreferences): TgRelayIntentFlag = TgRelayIntentFlag(
            read = { prefs.getString(KEY, null) },
            write = { value -> prefs.edit().putString(KEY, value).apply() },
        )
    }
}

/**
 * One producer for the flag (R12): the service writes it, the activity reads it, nobody keeps a second
 * copy. Prefs name comes from [CONFIG_PREFS], the same store the rest of the app's small facts use.
 */
internal fun android.content.Context.tgRelayIntentFlag(): TgRelayIntentFlag =
    TgRelayIntentFlag.fromPrefs(getSharedPreferences(CONFIG_PREFS, android.content.Context.MODE_PRIVATE))
