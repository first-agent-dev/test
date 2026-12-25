package dev.firstagent.androidbypass.acceptance

import java.lang.reflect.InvocationTargetException

fun main(args: Array<String>) {
    var failed = 0
    var passed = 0
    var skipped = 0
    var total = 0
    for (spec in args) {
        val parts = spec.split("#")
        val cls = Class.forName(parts[0])
        val method = cls.getMethod(parts[1])
        val instance = cls.getDeclaredConstructor().newInstance()
        // JUnit4 semantics, because a test that declares @Before/@After is written against them:
        // a fresh instance per test, every @Before first, every @After afterwards even when the
        // test threw. Without this, a teardown would silently never run and the verdict would lie.
        val befores = cls.methods.filter { it.isAnnotationPresent(org.junit.Before::class.java) }
        val afters = cls.methods.filter { it.isAnnotationPresent(org.junit.After::class.java) }
        total += 1
        var thrown: Throwable? = null
        try {
            befores.forEach { it.invoke(instance) }
            method.invoke(instance)
        } catch (e: InvocationTargetException) {
            thrown = e.cause
        } catch (e: Throwable) {
            thrown = e
        } finally {
            for (after in afters) {
                try {
                    after.invoke(instance)
                } catch (e: InvocationTargetException) {
                    if (thrown == null) thrown = e.cause
                } catch (e: Throwable) {
                    if (thrown == null) thrown = e
                }
            }
        }
        when {
            thrown == null -> {
                passed += 1
                println("PASS $spec")
            }
            thrown is org.junit.AssumptionViolatedException -> {
                skipped += 1
                println("SKIP $spec: ${thrown.message}")
            }
            else -> {
                failed += 1
                println("FAIL $spec: $thrown")
                thrown.printStackTrace()
            }
        }
    }
    println("TOTAL tests=$total failed=$failed skipped=$skipped")
    // This lightweight runner has no Gradle/JUnit report layer to reject skipped
    // cases later, so any skipped selector must fail the local verdict here.
    if (failed > 0 || skipped > 0) kotlin.system.exitProcess(1)
}
