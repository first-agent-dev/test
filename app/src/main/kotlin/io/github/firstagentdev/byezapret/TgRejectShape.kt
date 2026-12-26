package io.github.firstagentdev.byezapret

/**
 * CZ-31 (партия 4, данные замера 2026-12-26): what the client actually sent when the obf2 handshake
 * was refused.
 *
 * The storm in that journal was 11 823 rejects, **all** `BAD_INIT`. That single class cannot tell apart
 * three very different owners:
 *  - a client holding a **stale `dd` link** (obf2-shaped frame, wrong key) - the owner must replace the
 *    proxy entry in Telegram;
 *  - a client on a **legacy `ee`/FakeTLS link** from a release that handed those out (CZ-20): it speaks
 *    TLS, not obf2, so no secret of ours could ever have matched it - the entry must be deleted;
 *  - an **HTTP client** (browser, probe, another app hitting 127.0.0.1:1443).
 *
 * All three are decided by the first bytes of the init, before any decryption, so the classification is
 * shape-only and cheap: no secret, no domain, no client data ever leaves this function.
 *
 * The MTProto obf2 spec itself blacklists these first bytes (`0xef`, and the HTTP verbs), which is why
 * recognising them is not a heuristic about the network - it is the protocol's own "this is not obf2".
 */
object TgRejectShape {
    /** TLS record: `0x16` handshake, `0x03` major version, minor 0..4. A FakeTLS client starts here. */
    internal fun looksLikeTlsClientHello(init: ByteArray): Boolean =
        init.size >= 3 &&
            init[0] == 0x16.toByte() &&
            init[1] == 0x03.toByte() &&
            (init[2].toInt() and 0xFF) in 0..4

    /** The verbs obf2 forbids in bytes 0..4; a cleartext HTTP client will always present one. */
    private val HTTP_PREFIXES = listOf("GET ", "POST", "HEAD", "PUT ", "CONN", "OPTI", "DELE")

    internal fun looksLikeHttpRequest(init: ByteArray): Boolean =
        init.size >= 4 &&
            HTTP_PREFIXES.any { prefix ->
                prefix.indices.all { init[it] == prefix[it].code.toByte() }
            }

    /**
     * Classifies a refused init. Anything that is neither TLS nor HTTP but still failed obf2 parsing is
     * an obf2-shaped frame with a key we do not hold - the honest meaning of `BAD_INIT`.
     */
    fun classify(init: ByteArray): TgRejectReason = when {
        looksLikeTlsClientHello(init) -> TgRejectReason.TLS_HELLO
        looksLikeHttpRequest(init) -> TgRejectReason.HTTP_CLIENT
        else -> TgRejectReason.BAD_INIT
    }

    /** Human-facing explanation for the diagnostics screen and the stale-link hint. */
    fun explain(reason: TgRejectReason): String = when (reason) {
        TgRejectReason.TLS_HELLO -> "в Telegram осталась ссылка с FakeTLS (ee) из старой версии"
        TgRejectReason.HTTP_CLIENT -> "на порт приходит HTTP-клиент, а не Telegram"
        TgRejectReason.BAD_INIT -> "в Telegram ссылка с другим секретом"
        TgRejectReason.CLOSED_BEFORE_INIT -> "клиент закрыл сокет, не прислав init"
        TgRejectReason.INIT_TIMEOUT -> "клиент молчал до таймаута init"
        TgRejectReason.OTHER -> "причина не классифицирована"
    }
}
