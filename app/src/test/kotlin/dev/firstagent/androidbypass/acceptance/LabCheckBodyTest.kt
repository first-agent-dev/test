package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.LabCheckBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * CT-I09-1 / INV11 (I09-1): описание проверки должно стоять перед запуском ВСЕГДА, а не только пока
 * не было ни одного прогона. Именно поэтому владелец его и не видел: после первой же проверки
 * приложение показывало только её результат.
 */
class LabCheckBodyTest {
    @Test
    fun beforeTheFirstRunTheDisclosureStandsAlone() {
        assertEquals(listOf("что сделает"), LabCheckBody.of(goes = false, lastResult = null, disclosure = "что сделает"))
    }

    @Test
    fun afterARunTheDisclosureStillStandsFirstAndTheResultFollows() {
        assertEquals(
            listOf("что сделает", "Проверка закончена."),
            LabCheckBody.of(goes = false, lastResult = "Проверка закончена.", disclosure = "что сделает"),
        )
    }

    @Test
    fun whileItRunsThereIsNoPromiseOfWhatItWillDoNow() {
        assertEquals(listOf("Проверяю YouTube: 4 из 26"), LabCheckBody.of(goes = true, lastResult = "Проверяю YouTube: 4 из 26", disclosure = "что сделает"))
    }
}
