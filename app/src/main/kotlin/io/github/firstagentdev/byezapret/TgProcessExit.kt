package io.github.firstagentdev.byezapret

/**
 * F-rc11-3 (round-2 review): the field journal of 2026-12-27 recorded a process death with no `fatal`
 * line and no `stop` marker - the process was 27 s into a run it had just started, and the file could
 * not tell "the system killed us" from "we crashed natively". The platform knows: since API 30
 * `ActivityManager.getHistoricalProcessExitReasons` returns one record per ended process with a reason
 * code, and it needs neither a PC nor root.
 *
 * This file is the part a JVM test can prove: naming the code and picking the right record. The binder
 * adapter that fills these records lives in `TgRelayService`, where a `Context` and a background thread
 * already exist - a record list has no business in [TgJournal], whose contract is shape-only text.
 */
internal data class TgProcessExitRecord(
    val timestampMs: Long,
    /** `ActivityManager.REASON_*` value; the constants are literals here so this file stays Android-free. */
    val reason: Int,
    val processName: String?,
    val importance: Int,
    val description: String?,
)

internal object TgProcessExit {
    /**
     * `ActivityManager.REASON_*` names (API 30..35). Literals, not constants: referencing them would drag
     * `android.app` into a file that the local JVM gate compiles, and the mapping is what a reader needs.
     */
    fun reasonName(reason: Int): String = when (reason) {
        1 -> "EXIT_SELF"
        2 -> "SIGNALED"
        3 -> "LOW_MEMORY"
        4 -> "CRASH"
        5 -> "CRASH_NATIVE"
        6 -> "ANR"
        7 -> "INITIALIZATION_FAILURE"
        8 -> "PERMISSION_CHANGE"
        9 -> "EXCESSIVE_RESOURCE_USAGE"
        10 -> "USER_REQUESTED"
        11 -> "USER_STOPPED"
        12 -> "OTHER"
        13 -> "FREEZER"
        14 -> "PACKAGE_UPDATED"
        15 -> "PACKAGE_STATE_CHANGE"
        else -> "UNKNOWN"
    }

    /**
     * The newest record of *this* process that ended at or after [afterMs] - i.e. the death the run that
     * started at [afterMs] suffered. Records of another process of the same package (`:engine`, `:lab`,
     * `:validator`) are ignored: they die routinely and would name the wrong cause. A record whose
     * process name the platform did not fill in is kept, because dropping it would leave the reader with
     * nothing at all.
     */
    fun pick(records: List<TgProcessExitRecord>, processName: String?, afterMs: Long): TgProcessExitRecord? =
        records
            .filter { it.timestampMs >= afterMs }
            .filter { processName == null || it.processName == null || it.processName == processName }
            .maxByOrNull { it.timestampMs }
}
