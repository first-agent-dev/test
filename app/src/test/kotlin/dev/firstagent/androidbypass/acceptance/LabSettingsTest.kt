package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.LabSettings
import io.github.firstagentdev.byezapret.LabSettingsStore
import io.github.firstagentdev.byezapret.SettingsDraft
import io.github.firstagentdev.byezapret.SettingsReload
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lab settings (2026-12-25): decimal comma and dot are the same tenth; junk and out-of-range are refused. */
class LabSettingsTest {
    @Test
    fun tenthsAcceptOneDecimalWithCommaOrDot() {
        assertEquals(15, LabSettings.parseTenths("1,5"))
        assertEquals(15, LabSettings.parseTenths("1.5"))
        assertEquals(20, LabSettings.parseTenths("2"))
        assertEquals(0, LabSettings.parseTenths("0,0"))
        assertEquals(19, LabSettings.parseTenths(" 1,9 "))
    }

    @Test
    fun tenthsRefuseJunk() {
        for (text in listOf("", "два", "1,55", "1..5", "-1,5", "+1", "1.", ".5", "1,5,2", "999999999")) {
            assertNull("'$text'", LabSettings.parseTenths(text))
        }
    }

    @Test
    fun defaultsAreTheAcceptedOnesAndPatienceStaysBelowAnswer() {
        val defaults = LabSettings.DEFAULTS
        assertTrue(defaults.valid())
        assertEquals(10, defaults.windowLimit)
        assertEquals(5_000L, defaults.windowMs)
        assertEquals(2_000L, defaults.cooldownMs)
        assertEquals(5, defaults.fastStreak)
        assertEquals(200L, defaults.fastThresholdMs)
        assertEquals(1_900, defaults.answerMs)
        assertEquals(1_400L, defaults.patienceMs)
    }

    @Test
    fun outOfRangeFromTenthsIsRefused() {
        assertNull(LabSettings.fromTenths(windowLimit = 10, windowTenths = 50, cooldownTenths = 20, fastStreak = 5, fastThresholdMs = 200, answerTenths = 12))
        assertNull(LabSettings.fromTenths(windowLimit = 2, windowTenths = 50, cooldownTenths = 20, fastStreak = 5, fastThresholdMs = 200, answerTenths = 19))
        assertNull(LabSettings.fromTenths(windowLimit = 10, windowTenths = 50, cooldownTenths = 51, fastStreak = 5, fastThresholdMs = 200, answerTenths = 19))
        val accepted = LabSettings.fromTenths(windowLimit = 10, windowTenths = 50, cooldownTenths = 20, fastStreak = 5, fastThresholdMs = 200, answerTenths = 17)
        assertEquals(1_700, accepted?.answerMs)
        assertEquals(1_200L, accepted?.patienceMs)
    }

    /** CT-I07-13.1/13.2 (INV9.12, INV11.23, B14): both attempt choices default to 2 and stay in 1..3. */
    @Test
    fun attemptChoicesDefaultToTwoAndRefuseOutsideOneToThree() {
        assertEquals(2, LabSettings.DEFAULTS.pairAttempts)
        assertEquals(2, LabSettings.DEFAULTS.dialAttempts)
        assertFalse(LabSettings.DEFAULTS.copy(pairAttempts = 0).valid())
        assertFalse(LabSettings.DEFAULTS.copy(pairAttempts = 4).valid())
        assertFalse(LabSettings.DEFAULTS.copy(dialAttempts = 0).valid())
        assertFalse(LabSettings.DEFAULTS.copy(dialAttempts = 4).valid())
        assertTrue(LabSettings.DEFAULTS.copy(pairAttempts = 1, dialAttempts = 3).valid())
    }

    /**
     * CT-I07-14.1 (INV13.11, review F1): the diagnostics fields reload from the file only while the
     * owner has not typed since they were shown - unsaved typing is never reset by a resume.
     */
    @Test
    fun settingsReloadOnlyWhileUntouched() {
        val shown = listOf("10", "5,0", "2")
        assertTrue("untouched fields refresh from the file", SettingsReload.needed(shown, shown))
        assertFalse("any edit blocks the reload", SettingsReload.needed(shown, listOf("10", "5,0", "3")))
        assertFalse(
            "values are compared as a list, never glued together",
            SettingsReload.needed(listOf("1", "23"), listOf("12", "3")),
        )
        assertFalse("a screen that never showed settings does not reload over typing", SettingsReload.needed(emptyList(), shown))
    }

    @Test
    fun storeRoundTripsAttemptChoicesAndOldFilesFallBackToDefaults() {
        val dir = Files.createTempDirectory("lab-settings-attempts").toFile()
        try {
            val store = LabSettingsStore(dir.resolve("lab-settings.json"))
            val custom = LabSettings.DEFAULTS.copy(pairAttempts = 3, dialAttempts = 1)
            assertTrue(store.save(custom))
            assertEquals(custom, store.load())
            dir.resolve("lab-settings.json").writeText("{\"windowLimit\":10}")
            assertEquals("a file from before the choices means the defaults", LabSettings.DEFAULTS, store.load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun storeRoundTripsAndCorruptionFallsBackToDefaults() {
        val dir = Files.createTempDirectory("lab-settings").toFile()
        try {
            val store = LabSettingsStore(dir.resolve("lab-settings.json"))
            assertEquals(LabSettings.DEFAULTS, store.load())
            val custom = LabSettings(windowLimit = 7, windowMs = 8_000, cooldownMs = 1_500, fastStreak = 3, fastThresholdMs = 150, answerMs = 2_200)
            assertTrue(store.save(custom))
            assertEquals(custom, store.load())
            dir.resolve("lab-settings.json").writeText("{broken")
            assertEquals(LabSettings.DEFAULTS, store.load())
            assertFalse(store.save(custom.copy(answerMs = 1_200)))
        } finally {
            dir.deleteRecursively()
        }
    }
    /**
     * CT-I07-16.4 (INV13.11, adversarial CZ-02): the Activity-path draft tracker — shown values
     * reload only while untouched; any edit blocks the reload until the screen shows anew.
     */
    @Test
    fun settingsDraftReloadsOnlyWhileUntouched() {
        val draft = SettingsDraft()
        assertFalse("never shown: no reload over typing", draft.untouched(listOf("10", "5,0")))
        draft.show(listOf("10", "5,0"))
        assertTrue("untouched fields refresh from the file", draft.untouched(listOf("10", "5,0")))
        assertFalse("any edit blocks the reload", draft.untouched(listOf("10", "5,1")))
        draft.show(listOf("10", "5,1"))
        assertTrue("after showing anew the new values are the baseline", draft.untouched(listOf("10", "5,1")))
    }

}
