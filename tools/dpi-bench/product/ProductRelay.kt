import io.github.firstagentdev.byezapret.EngineDefaults
import io.github.firstagentdev.byezapret.EngineRelay
import io.github.firstagentdev.byezapret.ServiceHealth
import io.github.firstagentdev.byezapret.ServiceHosts
import java.io.File
import kotlin.concurrent.thread

/**
 * Runs the app's own relay, journal, engine copies and JNI wrapper on Linux. Only the Android service around
 * them is missing. Args: journal directory, strategy line, selected domain (empty: nothing is selected).
 * Every line of standard input is a switch: a strategy id, then its line. "stop" ends everything in the app's order.
 */
fun main(args: Array<String>) {
    val engine = EngineRelay(File(args[0]), network = { "wifi" }, onLinkFailure = { it.printStackTrace() }, onSelectedTraffic = {}, health = ServiceHealth {})
    val sites = if (args[2].isEmpty()) emptyList() else listOf("--hosts", ":${args[2]}")
    val services = ServiceHosts(if (args[2].isEmpty()) emptyMap() else mapOf(args[2] to "youtube"))
    fun line(text: String) = EngineDefaults.lineOf(sites + text.split(' ').filter(String::isNotEmpty) + EngineDefaults.neutralArguments())
    thread(isDaemon = true) {
        generateSequence(::readLine).takeWhile { it != "stop" }.forEach { command ->
            val started = System.nanoTime()
            val done = engine.switchTo(command.substringBefore(' '), line(command.substringAfter(' ')), services) { true }
            println("SWITCH ${command.substringBefore(' ')} $done ${(System.nanoTime() - started) / 1000} us, ${File("/proc/self/fd").list()?.size} descriptors")
        }
        engine.stop()
    }
    println("READY")
    println("EXIT ${runCatching { engine.run("bench", line(args[1]), services) }.exceptionOrNull() ?: "stopped"}")
}
