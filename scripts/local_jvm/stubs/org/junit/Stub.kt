package org.junit

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Test

/** Local-run stub of org.junit.Assert with junit semantics for the subset under test. */
object Assert {
    fun assertEquals(expected: Any?, actual: Any?) = assertEquals(null, expected, actual)

    fun assertEquals(message: String?, expected: Any?, actual: Any?) {
        if (expected != actual) fail(prefix(message) + "expected <$expected> but was <$actual>")
    }

    fun assertEquals(expected: Long, actual: Long) = assertEquals(null, expected as Any?, actual as Any?)

    fun assertEquals(message: String?, expected: Long, actual: Long) {
        if (expected != actual) fail(prefix(message) + "expected <$expected> but was <$actual>")
    }

    fun assertTrue(condition: Boolean) = assertTrue(null, condition)

    fun assertTrue(message: String?, condition: Boolean) {
        if (!condition) fail(prefix(message) + "expected true")
    }

    fun assertFalse(condition: Boolean) = assertFalse(null, condition)

    fun assertFalse(message: String?, condition: Boolean) {
        if (condition) fail(prefix(message) + "expected false")
    }

    fun fail(message: String? = null): Nothing = throw AssertionError(message ?: "assertion failed")

    private fun prefix(message: String?): String = if (message.isNullOrEmpty()) "" else "$message: "
}
