package dev.firstagent.androidbypass.acceptance

import java.lang.reflect.InvocationTargetException

fun main(args: Array<String>) {
    var failed = 0
    var total = 0
    for (spec in args) {
        val parts = spec.split("#")
        val cls = Class.forName(parts[0])
        val method = cls.getMethod(parts[1])
        val instance = cls.getDeclaredConstructor().newInstance()
        total += 1
        try {
            method.invoke(instance)
            println("PASS $spec")
        } catch (e: InvocationTargetException) {
            failed += 1
            println("FAIL $spec: ${e.cause}")
            e.cause?.printStackTrace()
        }
    }
    println("TOTAL tests=$total failed=$failed")
    if (failed > 0) kotlin.system.exitProcess(1)
}
