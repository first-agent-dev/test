package io.github.firstagentdev.byezapret

/**
 * CZ-28 (партия 4): the owner's switch for verbose TG diagnostics.
 *
 * The split is deliberate: everything needed to explain a run after the fact is written **always**
 * (reject classes, run markers, network, duration, fault class, route decisions). This switch only
 * raises detail *inside* a run - more rejects kept verbatim, the censored error text attached to a
 * session. It is persisted so a measurement run set up once stays set up.
 */
object TgDiagnosticsSettings {
    /** Same preferences file the relay config lives in, so one screen owns the whole TG contour. */
    val PREFS: String = CONFIG_PREFS

    /** Persisted boolean; absent means off. */
    const val KEY_EXTENDED_LOGGING = "tg_extended_logging"
}
