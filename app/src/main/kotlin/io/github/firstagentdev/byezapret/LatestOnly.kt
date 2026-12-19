package io.github.firstagentdev.byezapret

/**
 * Single-flight admission gate for engine operations (CT-I05-2.2): exactly one
 * operation may be in flight process-wide; a second attempt is rejected with Busy
 * and never queued. Pure Kotlin, JVM-testable.
 */
class LatestOnly {
    private var activeOperation: String? = null

    val busy: Boolean
        get() = activeOperation != null

    /** Read-only owner label for typed Busy feedback; admission remains single-threaded. */
    val owner: String?
        get() = activeOperation

    /** Returns false (Busy) while another operation is in flight. */
    fun tryBegin(operation: String): Boolean {
        if (activeOperation != null) return false
        activeOperation = operation
        return true
    }

    fun finish() {
        activeOperation = null
    }
}
