package io.github.firstagentdev.byezapret

/** What the kernel knows about one outgoing socket of the engine (`TCP_INFO`). */
internal data class TcpSocketState(
    val state: Int,
    val acked: Long,
    val received: Long,
    val unacked: Int,
    val retransmits: Int,
) {
    val connecting: Boolean get() = state == SYN_SENT

    companion object {
        private const val SYN_SENT = 2
        private const val FIELDS = 5

        /** The native reader returns [FIELDS] numbers per socket; null means the kernel gave no data. */
        fun parse(values: LongArray?): List<TcpSocketState> = (values ?: LongArray(0)).toList().chunked(FIELDS)
            .filter { it.size == FIELDS }
            .map { TcpSocketState(it[0].toInt(), it[1], it[2], it[3].toInt(), it[4].toInt()) }
    }
}

internal enum class HelloFate { NO_TCP, LOST, DELIVERED }

/**
 * CT-I07-1.4 (INV10): what happened to a ClientHello that got no answer. The kernel reports
 * sockets, not connections of the relay, so all sockets to the address that have received
 * nothing are asked. If they disagree there is no conclusion.
 */
internal object TcpState {
    fun fate(sockets: List<TcpSocketState>, helloBytes: Int): HelloFate? =
        sockets.filter { it.received == 0L }.map { socket ->
            when {
                socket.connecting -> HelloFate.NO_TCP
                // The SYN takes one number, so a delivered ClientHello gives at least helloBytes + 1.
                socket.unacked == 0 && socket.acked > helloBytes -> HelloFate.DELIVERED
                else -> HelloFate.LOST
            }
        }.distinct().singleOrNull()
}
