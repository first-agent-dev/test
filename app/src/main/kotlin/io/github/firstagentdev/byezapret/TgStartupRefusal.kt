package io.github.firstagentdev.byezapret

/**
 * CZ-24 (batch 2): one place that turns "the config does not describe a runnable relay" into the text
 * the service reports. Audited path: [TgRelayService] answers `RESULT_FAILED`, `MainActivity` turns it
 * into [TgUiPhase.FAILED], so the screen never sits in `STARTING` for a config it will never accept.
 * The mapping is extracted so that contract is witnessed by a JVM test instead of by reading code.
 */
internal object TgStartupRefusal {
    /** Null when the config can be started. */
    fun of(validation: TgConfigValidation): String? = when (validation) {
        is TgConfigValidation.Accepted -> null
        is TgConfigValidation.OldSchema ->
            "Настройки TG сохранены другой версией приложения (schemaVersion=${validation.version}); секрет не изменён"
        is TgConfigValidation.Rejected -> validation.reason
    }
}
