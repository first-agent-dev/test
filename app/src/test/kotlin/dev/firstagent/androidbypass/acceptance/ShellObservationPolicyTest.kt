package dev.firstagent.androidbypass.acceptance

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * Regression pins for the capture-observation policy: a truncated, timed-out,
 * or failed capture must never resolve to ABSENT or PRESENT. The defect this
 * guards against is a cut dump silently reading as "record absent" (E487).
 */
class ShellObservationPolicyTest {

    @Test
    fun completedCaptureWithRecordIsPresent() {
        assertEquals(
            ObservationVerdict.PRESENT,
            ShellObservationPolicy.classify(ShellCaptureState.COMPLETED, recordFound = true),
        )
    }

    @Test
    fun completedCaptureWithoutRecordIsAbsent() {
        assertEquals(
            ObservationVerdict.ABSENT,
            ShellObservationPolicy.classify(ShellCaptureState.COMPLETED, recordFound = false),
        )
    }

    @Test
    fun truncatedCaptureIsNeverAbsent() {
        for (recordFound in listOf(true, false)) {
            val verdict = ShellObservationPolicy.classify(ShellCaptureState.TRUNCATED, recordFound)
            assertEquals(
                "a cut capture cannot prove anything about record presence",
                ObservationVerdict.UNDETERMINED,
                verdict,
            )
            assertNotEquals(ObservationVerdict.ABSENT, verdict)
            assertNotEquals(ObservationVerdict.PRESENT, verdict)
        }
    }

    @Test
    fun timedOutCaptureIsUndetermined() {
        for (recordFound in listOf(true, false)) {
            assertEquals(
                ObservationVerdict.UNDETERMINED,
                ShellObservationPolicy.classify(ShellCaptureState.TIMED_OUT, recordFound),
            )
        }
    }

    @Test
    fun errorCaptureIsUndetermined() {
        for (recordFound in listOf(true, false)) {
            assertEquals(
                ObservationVerdict.UNDETERMINED,
                ShellObservationPolicy.classify(ShellCaptureState.ERROR, recordFound),
            )
        }
    }

    @Test
    fun truncatedFactComesFromCaptureStateNotTextLength() {
        // Presence and matchability are separate questions: how the capture
        // ended decides the verdict, not how much text arrived.
        assertEquals(false, TestShellCapture("", ShellCaptureState.COMPLETED).truncated)
        assertEquals(true, TestShellCapture("partial", ShellCaptureState.TRUNCATED).truncated)
        assertEquals(false, TestShellCapture("partial", ShellCaptureState.TIMED_OUT).truncated)
    }
}
