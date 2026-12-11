package io.github.firstagentdev.byezapret

import org.json.JSONArray

/** Keys of the durable candidate-recovery journal (`byedpi.candidate.journal`). */
internal const val KEY_JOURNAL_ACTIVE = "journal_active"
internal const val KEY_JOURNAL_PHASE = "journal_phase"
internal const val KEY_RECOVERY_ARGUMENTS_JSON = "recovery_arguments_json"
internal const val KEY_RECOVERY_WAS_RUNNING = "recovery_was_running"
internal const val KEY_CANDIDATE_ARGUMENTS_JSON = "candidate_arguments_json"

private val JOURNAL_KEYS = setOf(
    KEY_JOURNAL_ACTIVE,
    KEY_JOURNAL_PHASE,
    KEY_RECOVERY_ARGUMENTS_JSON,
    KEY_RECOVERY_WAS_RUNNING,
    KEY_CANDIDATE_ARGUMENTS_JSON,
)

/** Typed result of reading the candidate-recovery journal after a process restart. */
internal sealed interface CandidateJournalRead {
    /** The journal is complete and self-consistent: safe to restore the snapshot. */
    data class Valid(val recoveryArguments: List<String>, val recoveryWasRunning: Boolean) : CandidateJournalRead

    /** Some journal field exists but is missing, mistyped, unparsable or inconsistent. */
    object Corrupt : CandidateJournalRead

    /** No journal keys at all: there is nothing to recover. */
    object Absent : CandidateJournalRead
}

/**
 * Fail-closed reader for the candidate-recovery journal (F-02).
 *
 * Every field the writer always commits must be present with its written type,
 * both argv snapshots must parse as JSON string arrays, and
 * `recoveryWasRunning == true` must come with a non-empty recovery snapshot.
 * Any damage is [CandidateJournalRead.Corrupt] — never silently read as
 * "the baseline was not running" and never silently degraded to an empty argv.
 *
 * The phase value is only checked for presence: process-death recovery always
 * restores the durable pre-candidate snapshot and never resumes the interrupted
 * switch by phase. The written format is unchanged, so no schema version is
 * introduced (checklist F-02: version only on a real format change).
 */
internal fun readCandidateJournal(fields: Map<String, *>): CandidateJournalRead {
    if (JOURNAL_KEYS.none { it in fields }) return CandidateJournalRead.Absent
    val active = fields[KEY_JOURNAL_ACTIVE]
    if (active !is Boolean || !active) return CandidateJournalRead.Corrupt
    val phase = fields[KEY_JOURNAL_PHASE]
    if (phase !is String || phase.isEmpty()) return CandidateJournalRead.Corrupt
    val wasRunning = fields[KEY_RECOVERY_WAS_RUNNING]
    if (wasRunning !is Boolean) return CandidateJournalRead.Corrupt
    val recoveryArguments = (fields[KEY_RECOVERY_ARGUMENTS_JSON] as? String)?.let(::parseStringArray)
        ?: return CandidateJournalRead.Corrupt
    val candidateSnapshot = fields[KEY_CANDIDATE_ARGUMENTS_JSON]
    if (candidateSnapshot !is String || parseStringArray(candidateSnapshot) == null) {
        return CandidateJournalRead.Corrupt
    }
    if (wasRunning && recoveryArguments.isEmpty()) return CandidateJournalRead.Corrupt
    return CandidateJournalRead.Valid(recoveryArguments, wasRunning)
}

/** Returns the argv list, or null when the JSON is not an array of strings. */
private fun parseStringArray(encoded: String): List<String>? {
    val values = try {
        JSONArray(encoded)
    } catch (_: Exception) {
        return null
    }
    val result = ArrayList<String>(values.length())
    for (index in 0 until values.length()) {
        val value = values.opt(index)
        if (value !is String) return null
        result.add(value)
    }
    return result
}
