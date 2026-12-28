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
 * recognising them is not a guess about the network - it is the protocol's own "this is not obf2".
 *
 * **rc17 (H2): it is still a heuristic, and is now worded as one.** A *valid* obf2 frame carrying the
 * wrong key is random-looking, so a crafted or coincidental prefix can be labelled as a legacy `ee` link
 * or an HTTP client. The hints read "похоже, …" and the journal keeps the machine reason
 * (`TLS_HELLO`/`HTTP_CLIENT`/`BAD_INIT`); neither is proof of who connected, and the owner is never told
 * that it is.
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
        // rc17 (H2): both of these are *shapes*, not proofs. A crafted or coincidental prefix can look
        // like a TLS hello; the wording says "похоже" because the app cannot name the sender here.
        TgRejectReason.TLS_HELLO -> "похоже, в Telegram осталась ссылка с FakeTLS (ee) из старой версии"
        TgRejectReason.HTTP_CLIENT -> "похоже, на порт приходит HTTP-клиент, а не Telegram"
        // rc11: the 2026-12-27 storm proved this message can accuse the wrong party - the owner had
        // no stale entry, and we still cannot name the sender from the handshake alone (the journal's
        // `reject_owner` line can). Say what is known: the key did not match ours.
        TgRejectReason.BAD_INIT -> "клиент прислал рукопожатие с чужим ключом"
        TgRejectReason.CLOSED_BEFORE_INIT -> "клиент закрыл сокет, не прислав init"
        TgRejectReason.INIT_TIMEOUT -> "клиент молчал до таймаута init"
        TgRejectReason.OTHER -> "причина не классифицирована"
    }
}

/**
 * rc11 (owner's test 2026-12-27): `BAD_INIT` on 57 642 sockets could not say whether the client held a
 * wrong key or *we* applied a rule of our own - and the difference decides whose bug it is.
 *
 * The refusal text itself never reaches the journal (INV3: a storm must not leak an error string), so
 * this maps our own refusal constants to a fixed vocabulary of codes. Anything unrecognised is not
 * written at all: a whitelist cannot leak, a blacklist can.
 */
object TgRejectCause {
    const val CLOSED_BEFORE_INIT = "closed_before_init"
    const val INIT_TIMEOUT = "init_timeout"
    const val OBF2_TAG = "obf2_tag"
    const val OBF2_DC0 = "obf2_dc_zero"
    const val OBF2_SIZE = "obf2_size"
    const val OBF2_LENGTH = "obf2_length"
    const val SECRET_SHAPE = "secret_shape"
    const val GATE_FULL = "gate_full"

    /** The constant this refusal came from, or null when the text is not one of ours. */
    fun of(error: String?): String? = when {
        error == null -> null
        error.startsWith("Client sent no obf2 init within") -> INIT_TIMEOUT
        error == "Client closed before 64-byte obf2 init" -> CLOSED_BEFORE_INIT
        error == "Unsupported MTProto protocol tag" -> OBF2_TAG
        error == "Invalid DC index 0" -> OBF2_DC0
        error == "Handshake must be exactly 64 bytes" -> OBF2_SIZE
        error == "Unexpected AES-CTR output length" -> OBF2_LENGTH
        error == "Invalid 32-char hex secret" -> SECRET_SHAPE
        error == "handshake gate full" -> GATE_FULL
        else -> null
    }
}
