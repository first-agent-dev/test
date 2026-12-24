package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.LabDisclosure
import io.github.firstagentdev.byezapret.StrategyPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I09-1 / INV11 (I09-1): владелец должен видеть ДО нажатия, что проверка сейчас сделает и сколько
 * это займёт. Его слова 2026-12-24: «перед запуском проверка писала бы, что именно она сейчас сделает
 * и сколько это займёт». Раньше показывалось одно и то же общее описание, и только пока не было ни
 * одного прогона — то есть почти никогда.
 */
class LabDisclosureTest {
    @Test
    fun namesWhatItWillDoAndHowLongItTakes() {
        val text = LabDisclosure.of(strategies = 26, services = listOf("YouTube"))
        assertTrue("says how many strategies: $text", "26" in text)
        assertTrue("says for which services: $text", "YouTube" in text)
        assertTrue("says it is minutes, not a mystery: $text", "минут" in text)
        assertTrue("promises nothing about watching video: $text", "видео" in text)
    }

    @Test
    fun everySelectedServiceIsNamed() {
        val text = LabDisclosure.of(strategies = 26, services = listOf("YouTube", "Instagram"))
        assertTrue(text, "YouTube" in text && "Instagram" in text)
    }

    @Test
    fun withoutServicesItSaysThereIsNothingToCheckAndPromisesNoTime() {
        val text = LabDisclosure.of(strategies = 26, services = emptyList())
        assertTrue(text, "выберите сервисы" in text.lowercase())
        assertFalse("no empty promise of minutes: $text", "минут" in text)
    }

    @Test
    fun withoutStrategiesItSaysSoInsteadOfZeroMinutes() {
        val text = LabDisclosure.of(strategies = 0, services = listOf("YouTube"))
        assertTrue(text, "нет стратегий" in text.lowercase())
        assertFalse(text, "0 " in text)
    }

    /** The estimate has to come from the work, not be one sentence for everybody. */
    @Test
    fun theTimeGrowsWithTheWork() {
        val small = LabDisclosure.of(strategies = 5, services = listOf("YouTube"))
        val big = LabDisclosure.of(strategies = 26, services = listOf("YouTube", "Instagram"))
        assertFalse("different work, different promise: [$small] [$big]", small == big)
        assertTrue("the long one names more minutes: $big", minutes(big) > minutes(small))
    }

    private fun minutes(text: String): Int =
        Regex("(\\d+)\\s*[–-]\\s*(\\d+)\\s*минут").find(text)?.groupValues?.get(2)?.toInt()
            ?: Regex("(\\d+)\\s*минут").find(text)?.groupValues?.get(1)?.toInt()
            ?: 0

    /** The standard list has a ceiling (INV12.1): an absurd input must not promise an absurd wait. */
    @Test
    fun anAbsurdListIsCappedByTheStandardListSize() {
        val huge = LabDisclosure.of(strategies = 200, services = List(4) { "S$it" })
        val ceiling = LabDisclosure.of(strategies = StrategyPool.MAX_ENTRIES, services = List(4) { "S$it" })
        assertEquals("no promise beyond what the list can hold", ceiling, huge)
        assertTrue("and it still speaks in minutes: $huge", "минут" in huge)
    }
}
