package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.LifecycleOutcomeCodec
import io.github.firstagentdev.byezapret.LifecycleOutcomePhase
import io.github.firstagentdev.byezapret.LifecycleOutcomeRead
import io.github.firstagentdev.byezapret.LifecycleOutcomeRecord
import io.github.firstagentdev.byezapret.LifecycleOwnerOutcome
import io.github.firstagentdev.byezapret.lifecycleOutcomeAfterOwnerExit
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LifecycleOutcomeStoreTest {
    @Test
    fun codecRoundTripsEveryPhaseAndPreservesBoundedFailureDetail() {
        LifecycleOutcomePhase.entries.forEach { phase ->
            val message = if (phase == LifecycleOutcomePhase.FAILED) "Ошибка запуска: native returned -7" else null
            val record = LifecycleOutcomeRecord(runId = 42L, phase = phase, failureMessage = message)
            assertEquals(record, LifecycleOutcomeCodec.decode(LifecycleOutcomeCodec.encode(record)))
        }
    }

    @Test
    fun codecRejectsTruncatedCorruptUnknownVersionAndTrailingBytes() {
        val bytes = LifecycleOutcomeCodec.encode(
            LifecycleOutcomeRecord(1L, LifecycleOutcomePhase.FAILED, "failure"),
        )
        assertIOException { LifecycleOutcomeCodec.decode(bytes.copyOf(bytes.size - 1)) }
        assertIOException { LifecycleOutcomeCodec.decode(byteArrayOf(0, 1, 2)) }
        assertIOException { LifecycleOutcomeCodec.decode(bytes + byteArrayOf(0)) }
        assertIOException { LifecycleOutcomeCodec.decode(ByteArray(4096)) }

        val unknownVersion = bytes.copyOf().apply {
            this[7] = 2
        }
        assertIOException { LifecycleOutcomeCodec.decode(unknownVersion) }
    }

    @Test
    fun nextRunIdIsMonotonicAndFailsClosedAtOverflow() {
        assertEquals(1L, LifecycleOutcomeCodec.nextRunId(null))
        assertEquals(5L, LifecycleOutcomeCodec.nextRunId(LifecycleOutcomeRecord(4L, LifecycleOutcomePhase.STOPPED)))
        assertIOException {
            LifecycleOutcomeCodec.nextRunId(LifecycleOutcomeRecord(Long.MAX_VALUE, LifecycleOutcomePhase.STOPPED))
        }
    }

    @Test
    fun deadOwnerNeverReplaysRuntimeReadyAndCorruptionNeverDefaultsToStopped() {
        val stopped = lifecycleOutcomeAfterOwnerExit(
            LifecycleOutcomeRead.Found(LifecycleOutcomeRecord(8L, LifecycleOutcomePhase.STOPPED)),
        )
        assertEquals(LifecycleOwnerOutcome.Stopped(8L), stopped)

        val failed = lifecycleOutcomeAfterOwnerExit(
            LifecycleOutcomeRead.Found(LifecycleOutcomeRecord(9L, LifecycleOutcomePhase.FAILED, "native exit -9")),
        )
        assertEquals(LifecycleOwnerOutcome.Failed(9L, "native exit -9"), failed)

        val orphanedReady = lifecycleOutcomeAfterOwnerExit(
            LifecycleOutcomeRead.Found(LifecycleOutcomeRecord(10L, LifecycleOutcomePhase.READY)),
        )
        assertTrue(orphanedReady is LifecycleOwnerOutcome.Failed)
        assertTrue((orphanedReady as LifecycleOwnerOutcome.Failed).message.contains("READY"))

        val corrupt = lifecycleOutcomeAfterOwnerExit(LifecycleOutcomeRead.Corrupt("truncated"))
        assertTrue(corrupt is LifecycleOwnerOutcome.Failed)
        assertTrue((corrupt as LifecycleOwnerOutcome.Failed).message.contains("truncated"))
        assertEquals(LifecycleOwnerOutcome.NoPriorRun, lifecycleOutcomeAfterOwnerExit(LifecycleOutcomeRead.Missing))
    }

    @Test
    fun codecBoundsFailureTextAndRejectsInconsistentPhaseDetail() {
        try {
            LifecycleOutcomeCodec.encode(LifecycleOutcomeRecord(1L, LifecycleOutcomePhase.FAILED, "x".repeat(3000)))
            throw AssertionError("Oversized error detail was accepted")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("exceeds"))
        }

        try {
            LifecycleOutcomeRecord(1L, LifecycleOutcomePhase.STOPPED, "unexpected detail")
            throw AssertionError("STOPPED record accepted failure detail")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("Only FAILED"))
        }
    }

    private fun assertIOException(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IOException")
        } catch (_: IOException) {
            // Expected: malformed persistent state is never silently interpreted as STOPPED.
        }
    }
}
