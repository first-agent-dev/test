import io.github.firstagentdev.byezapret.CheckTargets
import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.EnginePorts
import io.github.firstagentdev.byezapret.Lab
import io.github.firstagentdev.byezapret.LabEngine
import io.github.firstagentdev.byezapret.NativeEngineCopy
import io.github.firstagentdev.byezapret.StrategyChecks
import io.github.firstagentdev.byezapret.StrategyPool
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.strategyHashOf
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.system.exitProcess

/**
 * The whole check of the app on Linux; only LabService around it is missing. Args: directory for the journal and
 * the results, certificate of the bench server, strategy lines (none: the standard list). Nothing is known about
 * the video servers, so the check asks YouTube for them through the strategies, as after an installation.
 */
fun main(args: Array<String>) {
    val directory = File(args[0])
    val strategies = args.drop(2).mapIndexed { at, line -> StrategyPoolEntry("line-${at + 1}", "", line, "bench") }.ifEmpty { StrategyPool.entries }
    val youtube = DomainSetDefaults.groups().map { it.copy(enabled = it.id == "youtube") }
    val journal = ConnectionJournal(directory).apply { start() }
    val checks = StrategyChecks(File(directory, StrategyChecks.FILE), "bench")
    val engine = LabEngine(
        copies = List(EnginePorts.COPIES, ::NativeEngineCopy),
        tcpState = { _, _ -> emptyList() },
        network = { "wifi" },
        log = journal::selected,
        tls = trusting(File(args[1])).socketFactory,
    )
    val state = engine.use {
        Lab(
            strategies = strategies,
            services = CheckTargets.of(DomainSetStore.selectionOf(youtube), emptyList(), "wifi"),
            engine = engine,
            checks = checks,
            network = "wifi",
            networkId = { "wifi/1" },
            control = { reaches("example.com") },
        ).run()
    }
    journal.close()
    val results = checks.read().checks.associateBy { it.line }
    for (strategy in strategies) {
        val result = results[strategyHashOf(strategy.sourceLine)]
        println("${(result?.verdict?.wire ?: "-").padEnd(8)}${(result?.ms?.let { "$it ms" } ?: "").padEnd(8)}${strategy.id.padEnd(9)}${strategy.sourceLine}")
    }
    println("STATE ${state.wire}")
    exitProcess(0)
}

private fun reaches(host: String): Boolean = try {
    Socket().use { it.connect(InetSocketAddress(host, 443), 3_000) }
    true
} catch (_: IOException) {
    false
}

private fun trusting(certificate: File): SSLContext {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null)
        setCertificateEntry("bench", certificate.inputStream().use(CertificateFactory.getInstance("X.509")::generateCertificate))
    }
    val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
    return SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }
}
