package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.CandidateJournalRead
import io.github.firstagentdev.byezapret.KEY_CANDIDATE_ARGUMENTS_JSON
import io.github.firstagentdev.byezapret.KEY_JOURNAL_ACTIVE
import io.github.firstagentdev.byezapret.KEY_JOURNAL_PHASE
import io.github.firstagentdev.byezapret.KEY_RECOVERY_ARGUMENTS_JSON
import io.github.firstagentdev.byezapret.KEY_RECOVERY_WAS_RUNNING
import io.github.firstagentdev.byezapret.readCandidateJournal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * F-02 contract: the recovery journal reader must fail closed on damage.
 *
 * A corrupt journal must never be read as "the baseline was not running" and
 * never as an empty argv snapshot; the recorded phase must never turn restore
 * into resume.
 */
class CandidateJournalTest {

    private fun completeJournal(
        active: Any? = true,
        phase: Any? = "recovering",
        recoveryJson: Any? = """["--split","2"]""",
        wasRunning: Any? = true,
        candidateJson: Any? = """["--split","3"]""",
    ): Map<String, *> = buildMap {
        active?.let { put(KEY_JOURNAL_ACTIVE, it) }
        phase?.let { put(KEY_JOURNAL_PHASE, it) }
        recoveryJson?.let { put(KEY_RECOVERY_ARGUMENTS_JSON, it) }
        wasRunning?.let { put(KEY_RECOVERY_WAS_RUNNING, it) }
        candidateJson?.let { put(KEY_CANDIDATE_ARGUMENTS_JSON, it) }
    }

    @Test
    fun completeJournalReadsAsValidRestoreSnapshot() {
        assertEquals(
            CandidateJournalRead.Valid(listOf("--split", "2"), recoveryWasRunning = true),
            readCandidateJournal(completeJournal()),
        )
        assertEquals(
            CandidateJournalRead.Valid(emptyList(), recoveryWasRunning = false),
            readCandidateJournal(completeJournal(recoveryJson = "[]", wasRunning = false)),
        )
        assertEquals(CandidateJournalRead.Absent, readCandidateJournal(emptyMap<String, Any?>()))
        assertEquals(
            "Unrelated keys must not be mistaken for a journal",
            CandidateJournalRead.Absent,
            readCandidateJournal(mapOf("some_other_key" to "value")),
        )
    }

    @Test
    fun damagedJournalIsCorruptNeverBaselineStoppedOrEmptyArgv() {
        val damages = mapOf(
            "active flag missing" to completeJournal(active = null),
            "active flag false with fields present" to completeJournal(active = false),
            "active flag mistyped" to completeJournal(active = "true"),
            "phase missing" to completeJournal(phase = null),
            "phase empty" to completeJournal(phase = ""),
            "phase mistyped" to completeJournal(phase = 7),
            "was-running missing" to completeJournal(wasRunning = null),
            "was-running mistyped" to completeJournal(wasRunning = "true"),
            "recovery snapshot missing" to completeJournal(recoveryJson = null),
            "recovery snapshot mistyped" to completeJournal(recoveryJson = 42),
            "recovery snapshot unparsable" to completeJournal(recoveryJson = "{corrupt"),
            "recovery snapshot not a string array" to completeJournal(recoveryJson = "[1,2]"),
            "running baseline with empty snapshot" to completeJournal(recoveryJson = "[]"),
            "candidate snapshot missing" to completeJournal(candidateJson = null),
            "candidate snapshot unparsable" to completeJournal(candidateJson = "not-json"),
            "candidate snapshot not a string array" to completeJournal(candidateJson = """[{"a":1}]"""),
            "partial journal without active flag" to mapOf(
                KEY_JOURNAL_PHASE to "recovering",
                KEY_RECOVERY_ARGUMENTS_JSON to """["--split","2"]""",
                KEY_RECOVERY_WAS_RUNNING to true,
                KEY_CANDIDATE_ARGUMENTS_JSON to "[]",
            ),
        )
        for ((label, fields) in damages) {
            assertEquals(label, CandidateJournalRead.Corrupt, readCandidateJournal(fields))
        }
    }

    @Test
    fun recordedPhaseNeverTurnsRestoreIntoResume() {
        // Restore-not-resume: the phase value is diagnostics-only. Every recorded
        // phase must yield the identical restore snapshot, so process-death
        // recovery can never continue an interrupted switch by phase.
        val snapshots = listOf("candidate_active", "recovering", "unknown-future-phase").map { phase ->
            readCandidateJournal(completeJournal(phase = phase))
        }
        assertEquals(1, snapshots.distinct().size)
        assertEquals(
            CandidateJournalRead.Valid(listOf("--split", "2"), recoveryWasRunning = true),
            snapshots.first(),
        )
        assertTrue(snapshots.first() is CandidateJournalRead.Valid)
    }
}
