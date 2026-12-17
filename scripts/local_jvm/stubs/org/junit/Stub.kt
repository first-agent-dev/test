package org.junit

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class Test

class AssumptionViolatedException(message: String) : RuntimeException(message)

/** Local-run stub of org.junit.Assume. */
object Assume {
    fun assumeTrue(condition: Boolean) {
        if (!condition) throw AssumptionViolatedException("assumption failed: expected true")
    }

    fun assumeTrue(message: String?, condition: Boolean) {
        if (!condition) throw AssumptionViolatedException(message ?: "assumption failed")
    }
}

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

    fun assertNotEquals(unexpected: Any?, actual: Any?) = assertNotEquals(null, unexpected, actual)

    fun assertNotEquals(message: String?, unexpected: Any?, actual: Any?) {
        if (unexpected == actual) fail(prefix(message) + "expected not to equal <$actual>")
    }

    fun assertTrue(condition: Boolean) = assertTrue(null, condition)

    fun assertTrue(message: String?, condition: Boolean) {
        if (!condition) fail(prefix(message) + "expected true")
    }

    fun assertFalse(condition: Boolean) = assertFalse(null, condition)

    fun assertFalse(message: String?, condition: Boolean) {
        if (condition) fail(prefix(message) + "expected false")
    }

    fun assertNull(actual: Any?) = assertNull(null, actual)

    fun assertNull(message: String?, actual: Any?) {
        if (actual != null) fail(prefix(message) + "expected null but was <$actual>")
    }

    fun assertNotNull(actual: Any?) = assertNotNull(null, actual)

    fun assertNotNull(message: String?, actual: Any?) {
        if (actual == null) fail(prefix(message) + "expected not null")
    }

    fun assertArrayEquals(expected: ByteArray, actual: ByteArray) = assertArrayEquals(null, expected, actual)

    fun assertArrayEquals(message: String?, expected: ByteArray, actual: ByteArray) {
        if (!expected.contentEquals(actual)) fail(prefix(message) + "byte arrays differ")
    }

    fun assertArrayEquals(expected: IntArray, actual: IntArray) = assertArrayEquals(null, expected, actual)

    fun assertArrayEquals(message: String?, expected: IntArray, actual: IntArray) {
        if (!expected.contentEquals(actual)) fail(prefix(message) + "int arrays differ")
    }

    fun assertArrayEquals(expected: LongArray, actual: LongArray) = assertArrayEquals(null, expected, actual)

    fun assertArrayEquals(message: String?, expected: LongArray, actual: LongArray) {
        if (!expected.contentEquals(actual)) fail(prefix(message) + "long arrays differ")
    }

    fun assertArrayEquals(expected: Array<out Any?>, actual: Array<out Any?>) = assertArrayEquals(null, expected, actual)

    fun assertArrayEquals(message: String?, expected: Array<out Any?>, actual: Array<out Any?>) {
        if (!expected.contentEquals(actual)) fail(prefix(message) + "object arrays differ")
    }

    fun fail(message: String? = null): Nothing = throw AssertionError(message ?: "assertion failed")

    private fun prefix(message: String?): String = if (message.isNullOrEmpty()) "" else "$message: "
}
