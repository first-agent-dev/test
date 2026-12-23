package io.github.firstagentdev.byezapret

import java.io.File
import java.io.IOException
import java.net.ServerSocket

/**
 * One engine run as the phone sees it: the relay and its journal on the public port, ByeDPI behind
 * them on a free one. Lives in the `:engine` process, where the engine's sockets can be read.
 */
internal class EngineRelay(
    journalDirectory: File,
    strategy: String,
    services: ServiceHosts,
    network: () -> String,
    onLinkFailure: (Exception) -> Unit,
) {
    @Volatile private var relayFailure: Throwable? = null
    private val enginePort = ServerSocket(0, 1, Relay.LOOPBACK).use { it.localPort }
    private val journal = ConnectionJournal(journalDirectory)
    private val relay = Relay(
        enginePort = enginePort,
        strategy = strategy,
        services = services,
        log = journal,
        network = network,
        tcpState = { address, port -> TcpSocketState.parse(ByedpiNativeBridge.nativeTcpSockets(address.address, port)) },
        onLinkFailure = onLinkFailure,
        onFailure = {
            relayFailure = it
            ByedpiNativeBridge.nativeRequestStop() // an engine nobody can reach must not look alive
        },
    )

    /** Blocks until the engine stops and returns its exit code. */
    fun run(arguments: List<String>): Int {
        try {
            relay.open(EngineDefaults.DEFAULT_LISTENER_PORT)
        } catch (failure: IOException) {
            throw IOException("Порт ${EngineDefaults.DEFAULT_LISTENER_PORT} занят другим приложением", failure)
        }
        journal.start()
        val code = try {
            ByedpiNativeBridge.nativeRun(EngineDefaults.behindRelay(arguments, enginePort).toTypedArray())
        } finally {
            relay.close()
            journal.close()
        }
        relayFailure?.let { throw IOException("Сбой релея: ${it.message ?: it.javaClass.simpleName}", it) }
        return code
    }

    /** First step of a stop: otherwise the engine's exit would look like broken connections. */
    fun stopTraffic() = relay.close()
}
