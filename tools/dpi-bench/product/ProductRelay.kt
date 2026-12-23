import io.github.firstagentdev.byezapret.ByedpiNativeBridge
import io.github.firstagentdev.byezapret.EngineDefaults
import io.github.firstagentdev.byezapret.EngineRelay
import io.github.firstagentdev.byezapret.ServiceHosts
import java.io.File

/**
 * Runs the app's own relay, journal and JNI wrapper on Linux. Only the Android service around them is missing.
 * Args: journal directory, then the strategy line in one argument. SIGTERM stops it in the app's order.
 */
fun main(args: Array<String>) {
    val engine = EngineRelay(
        journalDirectory = File(args[0]),
        strategy = "bench",
        services = ServiceHosts(mapOf("googlevideo.com" to "youtube")),
        network = { "wifi" },
        onLinkFailure = { it.printStackTrace() },
    )
    val main = Thread.currentThread()
    Runtime.getRuntime().addShutdownHook(
        Thread {
            engine.stopTraffic()
            ByedpiNativeBridge.nativeRequestStop()
            main.join(5_000)
        },
    )
    println("READY")
    val line = args[1].split(' ').filter(String::isNotEmpty)
    println("EXIT ${engine.run(EngineDefaults.neutralArguments() + line)}")
}
