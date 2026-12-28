package io.github.firstagentdev.byezapret

/**
 * rc16 (D-rc16-1, D-rc16-5): a start that arrives while the relay is already starting or running.
 *
 * rc15 answered this with one comparison - `busyPort == config.port` - so a second start with the
 * same port but different domains or H2 settings adopted the generation and announced READY for a
 * config the session never used. The audit called that a false READY; the fix is not a bigger `if` in
 * the service but one named decision that the service cannot bypass:
 *
 * - the same run ([TgRelayConfig.sameRunAs]) is adopted, because "Start" pressed twice is one run;
 * - anything else is refused with a reason the owner can act on, and the running config is untouched;
 * - a busy relay with no known config is refused too. It used to fall through both `when` branches and
 *   answer nothing at all, leaving the screen in STARTING forever (D-rc16-5).
 *
 * The reason never carries the secret or the domains: it is shown in the UI and lands in logcat.
 */
internal sealed interface TgBusyStart {
    /** The request describes the run already in progress: adopt its generation and announce READY. */
    data object Adopt : TgBusyStart

    /** The request cannot run as asked; [reason] is shown to the owner. The running config is untouched. */
    data class Refuse(val reason: String) : TgBusyStart

    companion object {
        const val REASON_OTHER_PORT_PREFIX = "TG-релей уже запущен на порту"
        const val REASON_CHANGED = "Настройки TG изменились — остановите прокси и запустите снова"
        const val REASON_NO_ACTIVE = "TG-релей уже запускается — повторите через секунду"

        fun decide(active: TgRelayConfig?, incoming: TgRelayConfig): TgBusyStart = when {
            active == null -> Refuse(REASON_NO_ACTIVE)
            active.sameRunAs(incoming) -> Adopt
            active.port != incoming.port -> Refuse("$REASON_OTHER_PORT_PREFIX ${active.port}")
            else -> Refuse(REASON_CHANGED)
        }
    }
}
