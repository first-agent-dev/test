package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.SettingsErrorText
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * CT-I09-2 / INV12.7 (I09-2): убрав отдельный view ошибки, мы не потеряли ни одного сообщения.
 * В него уходили три: отклонённая конфигурация, неподтверждённая конфигурация движка и ошибка прокси.
 * Теперь все три идут в одну строку — и когда всё хорошо, она пуста.
 */
class SettingsErrorTextTest {
    private val unverified = "Конфигурация движка не подтверждена."

    @Test
    fun aRejectedConfigurationComesFirst() {
        assertEquals(
            "Hostlist отклонён: пустой",
            SettingsErrorText.of("Hostlist отклонён: пустой", attributionUnverified = true, proxyError = "прокси упал", unverifiedText = unverified),
        )
    }

    @Test
    fun anUnconfirmedEngineConfigurationIsStillShown() {
        assertEquals(unverified, SettingsErrorText.of("", attributionUnverified = true, proxyError = "прокси упал", unverifiedText = unverified))
    }

    @Test
    fun aProxyErrorIsStillShown() {
        assertEquals("прокси упал", SettingsErrorText.of("", attributionUnverified = false, proxyError = "прокси упал", unverifiedText = unverified))
    }

    @Test
    fun whenAllIsWellTheLineIsEmptyAndRendersNothing() {
        assertEquals("", SettingsErrorText.of("", attributionUnverified = false, proxyError = null, unverifiedText = unverified))
        assertEquals("", SettingsErrorText.of("   ", attributionUnverified = false, proxyError = null, unverifiedText = unverified))
    }
}
