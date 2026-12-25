package io.github.firstagentdev.byezapret

import org.json.JSONArray
import org.json.JSONObject

/** Closed list of attempt outcomes (ADR-0001 §17.3). [blamesStrategy]: whether it counts against the strategy. */
internal enum class Outcome(val wire: String, val blamesStrategy: Boolean) {
    OK("ok", false),
    DNS("dns", false),
    NO_TCP("no-tcp", false),
    /** INV10.11 (B3/P4): the engine itself refused — non-zero SOCKS5 reply code, kept in `engine_code`. */
    ENGINE_REFUSED("engine-refused", false),
    HELLO_LOST("hello-lost", true),
    SILENT("silent", true),
    NO_REPLY("no-reply", true),
    RESET("reset", true),
    ALERT("alert", true),
    NOT_TLS("not-tls", true),
    CANCELLED("cancelled", false),
    UNKNOWN("unknown", false),
}

/** Who closed the connection. [CUT]: the engine closed it in the middle of a TLS record or with a reset. */
internal enum class ConnectionEnd(val wire: String) { APP("app"), SERVER("server"), CUT("cut"), STOPPED("stopped") }

/** One try of one address through one strategy. [tcp] is kept for failures only. */
internal data class Attempt(
    val strategy: String,
    val ip: String,
    val outcome: Outcome,
    val ms: Long,
    val tcp: List<TcpSocketState> = emptyList(),
    /** INV10.11: the engine's SOCKS5 reply code, only for [Outcome.ENGINE_REFUSED]. */
    val engineCode: Int? = null,
)

/** CT-I07-1.2 (INV10): the path of one connection to a selected service. */
internal data class ConnectionRecord(
    val time: Long,
    val network: String,
    val service: String,
    val host: String,
    val proto: String,
    val helloBytes: Int,
    val attempts: List<Attempt>,
    val firstByteMs: Long?,
    val up: Long,
    val down: Long,
    val stall: Stall?,
    val pauseMs: Long,
    val end: ConnectionEnd,
    /** Who asked: null is an app, [LAB] our own check. */
    val origin: String? = null,
) {
    fun json(): JSONObject = JSONObject()
        .put("net", network)
        .put("service", service)
        .put("host", host)
        .put("proto", proto)
        .put("hello", helloBytes)
        .put("attempts", JSONArray(attempts.map(::attemptJson)))
        .put("first_byte_ms", firstByteMs)
        .put("up", up)
        .put("down", down)
        .put("pause_ms", pauseMs.takeIf { stall != null })
        .put("stall", stall?.wire)
        .put("end", end.wire)
        .put("origin", origin)

    private fun attemptJson(attempt: Attempt): JSONObject = JSONObject()
        .put("strategy", attempt.strategy)
        .put("ip", attempt.ip)
        .put("outcome", attempt.outcome.wire)
        .put("ms", attempt.ms)
        .put("engine_code", attempt.engineCode)
        .put(
            "tcp",
            attempt.tcp.takeIf { it.isNotEmpty() }?.let { sockets ->
                JSONArray(
                    sockets.map { socket ->
                        JSONObject()
                            .put("state", socket.state)
                            .put("acked", socket.acked)
                            .put("received", socket.received)
                            .put("unacked", socket.unacked)
                            .put("retrans", socket.retransmits)
                    },
                )
            },
        )

    companion object {
        const val LAB = "lab"
    }
}
