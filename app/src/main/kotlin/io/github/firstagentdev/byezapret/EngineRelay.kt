package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch

/**
 * One engine run as the phone sees it: the relay and its journal on the public port, ByeDPI copies
 * behind them on free ones. Lives in the `:engine` process, where the engines' sockets can be read.
 * [onSelectedTraffic]: a connection to a selected service has ended. Called on the relay's thread.
 * [health] hears of every attempt as soon as it is decided.
 */
internal class EngineRelay(
    journalDirectory: File,
    network: () -> String,
    onLinkFailure: (Exception) -> Unit,
    private val onSelectedTraffic: () -> Unit,
    private val health: ServiceHealth,
    /** CT-I07-13.1 (INV9.12, B14): owner setting, read from LabSettings at engine start. */
    dialAttempts: Int = Relay.DEFAULT_DIAL_ATTEMPTS,
) {
    private val ended = CountDownLatch(1)
    @Volatile private var failure: IOException? = null
    @Volatile private var working: EngineRoute? = null
    private val journal = ConnectionJournal(journalDirectory)
    private val relay = Relay(
        log = object : ConnectionLog by journal {
            override fun selected(record: ConnectionRecord) {
                journal.selected(record)
                health.ended(record)
                onSelectedTraffic()
            }

            override fun decided(service: String?, host: String, strategyId: String, network: String, outcome: Outcome, ms: Long) =
                health.decided(service, host, strategyId, network, outcome, ms)
        },
        network = network,
        tcpState = { address, port -> TcpSocketState.parse(ByedpiNativeBridge.nativeTcpSockets(address.address, port)) },
        onLinkFailure = onLinkFailure,
        onFailure = { fail("Сбой релея: ${it.message ?: it.javaClass.simpleName}", it) },
        dialAttempts = dialAttempts,
    )
    private val ports = EnginePorts(List(EnginePorts.COPIES, ::NativeEngineCopy), relay::closeLinks, ::engineEnded)

    /** True once the public port is ours and both engines answer behind it. */
    val isServing: Boolean get() = working != null

    /** Blocks until [stop], or throws the reason why the engine cannot go on. */
    fun run(strategyId: String, line: EngineLine, services: ServiceHosts) {
        try {
            relay.open(EngineDefaults.DEFAULT_LISTENER_PORT)
        } catch (busy: IOException) {
            throw IOException("Порт ${EngineDefaults.DEFAULT_LISTENER_PORT} занят другим приложением", busy)
        }
        journal.start()
        try {
            val neutral = ports.openNeutral()
            val strategy = if (neutral == null) null else ports.open(strategyId, line.arguments)
            when {
                ended.count == 0L -> {} // stopped meanwhile
                neutral == null || strategy == null -> fail("ByeDPI не запустился")
                else -> EngineRoute(strategy, neutral, services).let {
                    relay.start(it)
                    working = it
                }
            }
            ended.await()
        } finally {
            relay.close() // before the engines: otherwise their exit would look like broken connections
            journal.close()
            ports.close()
        }
        failure?.let { throw it }
    }

    /**
     * CT-I07-2.5: another strategy without a restart. [accept] has the last word once its copy runs:
     * the service checks that it is not stopping and writes the new run down. False: nothing has changed.
     */
    fun switchTo(strategyId: String, line: EngineLine, services: ServiceHosts, accept: () -> Boolean): Boolean {
        val present = working ?: return false
        val strategy = ports.open(strategyId, line.arguments, pinned = setOf(present.strategy)) ?: return false
        if (!accept()) return false
        val route = EngineRoute(strategy, present.neutral, services)
        working = route
        relay.switchTo(route)
        if (!ports.isRunning(strategy)) engineEnded(strategy) // it ended while it was nobody's strategy yet
        return true
    }

    /** Ends the connections at once. [run] stops the engines and returns. */
    fun stop() {
        relay.close()
        ended.countDown()
    }

    /** An engine nobody can reach must not look alive. */
    private fun engineEnded(port: EnginePort) {
        val route = working
        if (route == null || port.port == route.strategy.port || port.port == route.neutral.port) fail("ByeDPI завершился неожиданно")
        else relay.closeLinks(port)
    }

    private fun fail(message: String, cause: Throwable? = null) {
        if (ended.count > 0 && failure == null) failure = IOException(message, cause)
        ended.countDown()
    }
}
