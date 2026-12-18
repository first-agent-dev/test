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
        total += 1
        try {
            method.invoke(instance)
            passed += 1
            println("PASS $spec")
        } catch (e: InvocationTargetException) {
            val cause = e.cause
            if (cause is org.junit.AssumptionViolatedException) {
                skipped += 1
                println("SKIP $spec: ${cause.message}")
            } else {
                failed += 1
                println("FAIL $spec: $cause")
                cause?.printStackTrace()
            }
        }
    }
    println("TOTAL tests=$total failed=$failed skipped=$skipped")
    // This lightweight runner has no Gradle/JUnit report layer to reject skipped
    // cases later, so any skipped selector must fail the local verdict here.
    if (failed > 0 || skipped > 0) kotlin.system.exitProcess(1)
}
