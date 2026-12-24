package io.github.firstagentdev.byezapret

/**
 * CT-I09-2 (INV12.7): единственная строка ошибок на экране настроек.
 *
 * I09-2 убрал отдельный view ошибки: владелец просил, чтобы в рендере остались только перечисленные
 * им пункты. Но вместе с тем view нельзя потерять ни одно из трёх сообщений, которые в него уходили, —
 * поэтому выбор между ними живёт здесь, в чистом Kotlin, и закрыт тестом.
 */
internal object SettingsErrorText {
    fun of(validationError: String, attributionUnverified: Boolean, proxyError: String?, unverifiedText: String): String =
        validationError.ifBlank { if (attributionUnverified) unverifiedText else proxyError ?: "" }
}
