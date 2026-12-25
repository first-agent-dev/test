package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CheckProgress
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.CheckStatus
import io.github.firstagentdev.byezapret.LabStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I09-2 / INV11: пока проверка идёт, экран говорит, что она делает прямо сейчас. Владелец, 2026-12-25:
 * «расширить вывод информации в статусы проверки, когда она идёт. всё ещё неинформативно».
 *
 * Два правила проверяются отдельно, потому что оба легко потерять: INV10 — чего проверка не знает, того на
 * экране нет; INV11.11 — имя сервера не приговаривается.
 */
class LabStatusTest {
    private val now = 1_000_000L
    private val numbers = mapOf("pool-33" to 5, "pool-11" to 1)

    private fun status(
        state: CheckState = CheckState.RUNNING,
        progress: CheckProgress? = CheckProgress("youtube", 5, 26, false, "rr2---vimpelcom-vog2.googlevideo.com", "hello-lost", 2, 3),
        trying: String? = "pool-33",
        skipped: List<String> = emptyList(),
        updated: Long = now,
    ) = CheckStatus("cellular", state, updated, progress, trying, skipped)

    @Test
    fun whileItRunsTheScreenSaysWhatItIsDoingThisVeryMoment() {
        val lines = LabStatus.of(status(), startedAt = now - 161_000, now = now, numbers = numbers)
        assertEquals("YouTube, LTE: проверено стратегий 5 из 26", lines.first())
        assertTrue(lines.joinToString("\n"), "Сейчас проверяем: #5" in lines)
        assertTrue(lines.joinToString("\n"), "Обращаемся к имени: rr2---vimpelcom-vog2.googlevideo.com" in lines)
        assertTrue(lines.joinToString("\n"), "Прошлая попытка: приветствие ушло, ответа нет" in lines)
        assertTrue(lines.joinToString("\n"), "Ответили: 2 из 5 проверенных" in lines)
        assertTrue(lines.joinToString("\n"), "Идёт 2 мин 41 с" in lines)
    }

    @Test
    fun whatTheCheckDoesNotKnowIsNotOnTheScreen() {
        val poor = status(progress = CheckProgress("youtube", 0, 26, false), trying = null)
        val text = LabStatus.of(poor, startedAt = null, now = now, numbers = numbers).joinToString("\n")
        assertTrue(text, "Обращаемся к имени" !in text)
        assertTrue(text, "Прошлая попытка" !in text)
        assertTrue(text, "Ответили" !in text)
        assertTrue(text, "Идёт" !in text)
    }

    /** INV11.11: сколько бы раз имя ни промолчало, это наблюдение, а не приговор. */
    @Test
    fun aSilentNameIsAnObservationAndNeverASentence() {
        val text = LabStatus.of(status(), startedAt = null, now = now, numbers = numbers).joinToString("\n")
        assertTrue(text, "Имя не ответило по TCP 3 раза подряд" in text)
        assertTrue(text, "Это наблюдение, а не приговор: имя не выключается." in text)

        val once = LabStatus.of(status(progress = CheckProgress("youtube", 5, 26, false, null, "no-tcp", 2, 1)), null, now, numbers).joinToString("\n")
        assertTrue("один отказ — шум сети, о нём не говорим: $once", "не ответило по TCP" !in once)
    }

    /** INV13.7 и INV11.14: «проверить не удалось» не имеет права звучать как «стратегии плохие». */
    @Test
    fun aCheckWithoutAnyAnswerDoesNotBlameTheStrategies() {
        val text = LabStatus.of(status(state = CheckState.NO_ANSWER, progress = null), null, now, numbers).joinToString("\n")
        assertTrue(text, "Проверить не удалось: ни один сервер не ответил. Это не приговор стратегиям." in text)
        assertTrue(text, "Сеть: LTE" in text)
    }

    @Test
    fun aFinishedCheckSaysHowLongItTookAndARunningOneSaysHowLongItHasBeen() {
        val done = status(state = CheckState.DONE, progress = null, updated = now - 100_000)
        val finished = LabStatus.of(done, startedAt = now - 280_000, now = now, numbers = numbers).joinToString("\n")
        assertTrue(finished, "Длилась 3 мин 0 с" in finished)
        // У идущей проверки конец — сейчас, у законченной — её последняя запись: иначе «длилась» росло бы вечно.
        val running = LabStatus.of(status(), startedAt = now - 60_000, now = now, numbers = numbers).joinToString("\n")
        assertTrue(running, "Идёт 1 мин 0 с" in running)
        assertTrue(running, "Длилась" !in running)
    }

    @Test
    fun aCheckThatStoppedWritingSaysItWasInterrupted() {
        val gone = status(updated = now - 600_000)
        assertEquals(LabStatus.INTERRUPTED, LabStatus.of(gone, null, now, numbers).first())
    }

    @Test
    fun whatWasLeftOutBecauseOfCrashesIsCountedAndTheStrategyGoesByItsNumber() {
        val text = LabStatus.of(status(skipped = listOf("pool-11", "pool-30")), null, now, numbers).joinToString("\n")
        assertTrue(text, "Пропущено из-за сбоев: 2" in text)
        assertEquals("#5", LabStatus.label("pool-33", numbers))
        assertEquals("pool-99", LabStatus.label("pool-99", numbers))
    }

    /** E509: «нечего проверять» и «сорвалось» — разные вещи, и ни одна не винит сеть. */
    @Test
    fun nothingToCheckAndABrokenRunAreToldApartFromASilentNetwork() {
        val nothing = LabStatus.of(status(state = CheckState.NOTHING_TO_CHECK, progress = null, trying = null), null, now, numbers).joinToString("\n")
        assertTrue(nothing, "Проверять было нечего" in nothing)
        assertTrue(nothing, "ни один сервер не ответил" !in nothing)

        val broken = LabStatus.of(status(state = CheckState.BROKEN, progress = null, trying = null), null, now, numbers).joinToString("\n")
        assertTrue(broken, "Проверка сорвалась" in broken)
        assertTrue("пользователь её не останавливал: $broken", "Проверка остановлена" !in broken)
    }

    /** CT-I07-5.2 (INV11.19): «адреса не отвечают» — не «ни один сервер не ответил», и наоборот. */
    @Test
    fun noAddressIsToldApartFromNoAnswer() {
        val noAddress = LabStatus.of(status(state = CheckState.NO_ADDRESS, progress = null, trying = null), null, now, numbers).joinToString("\n")
        assertTrue(noAddress, "Адреса не отвечают" in noAddress)
        assertTrue(noAddress, "ни один сервер не ответил" !in noAddress)

        val noAnswer = LabStatus.of(status(state = CheckState.NO_ANSWER, progress = null, trying = null), null, now, numbers).joinToString("\n")
        assertEquals("Проверить не удалось: ни один сервер не ответил. Это не приговор стратегиям. Повторите через 15 минут.", noAnswer.lines().first())
    }

    /** CT-I07-11.1 (INV11.22, B7/P11): «Google не отвечает» — не «нет интернета», на экране тоже. */
    @Test
    fun googleSilentIsToldApartFromNoInternetOnScreen() {
        val silent = LabStatus.of(status(state = CheckState.GOOGLE_SILENT, progress = null, trying = null), null, now, numbers).joinToString("\n")
        assertTrue(silent, "Google не отвечает" in silent)
        assertTrue(silent, "Нет интернета" !in silent)
    }

    @Test
    fun withoutAnyCheckThereIsNothingToSay() {
        assertEquals(emptyList<String>(), LabStatus.of(null, null, now, numbers))
    }
    /**
     * CT-I07-16.2 (INV13.14, adversarial CZ-15): the screen headline agrees with the report —
     * kept measurements are not "the check showed nothing".
     */
    @Test
    fun noControlHeadlineKeepsMeasuredServicesHonest() {
        val ended = status(state = CheckState.NO_CONTROL, progress = null)
        val measured = LabStatus.of(ended, startedAt = now - 60_000, now = now, numbers = numbers, measured = true).joinToString("\n")
        assertTrue(measured, "измеренные" in measured)
        assertTrue(measured, "ничего не показала" !in measured)

        val empty = LabStatus.of(ended, startedAt = now - 60_000, now = now, numbers = numbers).joinToString("\n")
        assertTrue(empty, "проверка ничего не показала" in empty)
    }

}
