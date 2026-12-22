package dev.firstagent.androidbypass.acceptance

/**
 * Shared, JVM-testable capture-observation policy for acceptance tests.
 *
 * A bounded shell capture is evidence, and evidence has completion states.
 * This policy pins the rule the E487 work paid for: a cut, timed-out, or failed
 * capture can never prove absence, and text glimpsed in partial output is
 * diagnostic-only — never a PRESENT match, never an ABSENT claim.
 *
 * Channel-blindness rule: claiming that a channel is blind is only sound with
 * independent evidence — another channel observed the expected record while
 * this one completed a capture without it. "Not observed" is never "absent".
 */
enum class ShellCaptureState {
    COMPLETED,
    TRUNCATED,
    TIMED_OUT,
    ERROR,
}

/** One bounded shell capture: the captured text plus how the capture ended. */
data class TestShellCapture(
    val text: String,
    val state: ShellCaptureState,
) {
    val truncated: Boolean
        get() = state == ShellCaptureState.TRUNCATED
}

/** What one capture proves about the presence of the looked-for record. */
enum class ObservationVerdict {
    PRESENT,
    ABSENT,
    UNDETERMINED,
}

object ShellObservationPolicy {
    /**
     * Presence verdict for one bounded shell capture:
     * - TRUNCATED / TIMED_OUT / ERROR -> UNDETERMINED (never ABSENT, never
     *   PRESENT: partial finds stay diagnostic-only),
     * - COMPLETED + record found -> PRESENT (presence is proven even when the
     *   record's text is blank or unusable),
     * - COMPLETED + no record -> ABSENT.
     *
     * Matchability is a separate question: a record is usable for text matching
     * only when the verdict is PRESENT and its text is non-blank.
     */
    fun classify(state: ShellCaptureState, recordFound: Boolean): ObservationVerdict = when {
        state != ShellCaptureState.COMPLETED -> ObservationVerdict.UNDETERMINED
        recordFound -> ObservationVerdict.PRESENT
        else -> ObservationVerdict.ABSENT
    }
}
