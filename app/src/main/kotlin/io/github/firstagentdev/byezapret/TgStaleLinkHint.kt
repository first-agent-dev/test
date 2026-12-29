package io.github.firstagentdev.byezapret

/**
 * CZ-30 (партия 4): the owner waited minutes in front of "подключение прокси…" while 11 823 rejects
 * were telling us exactly what was wrong. The relay knew, the screen did not.
 *
 * This is the decision, as a pure function: given the rejects of the last minute by class and the number
 * of live sessions, say which client-side mistake the storm almost certainly is - or say nothing.
 * Silence when the evidence is thin is part of the contract: a wrong hint sends the owner to re-import a
 * link that was fine.
 */
enum class TgStaleLinkHint {
    /** TLS ClientHello storm: the entry is a legacy `ee`/FakeTLS link this build never could serve. */
    LEGACY_EE_ENTRY,

    /** obf2-shaped frames with a key we do not hold: the entry carries an older `dd` secret. */
    STALE_DD_LINK,

    /** Cleartext HTTP storm: something that is not Telegram is hitting the port. */
    HTTP_CLIENT_STORM,

    /**
     * CT-I07-23.13: traffic is flowing on the entry in use AND old-secret knocks dominate beside
     * it - a second, stale entry is storming while the working one works. No rotation (INV18.4);
     * the owner removes the stale entry, by the concrete path.
     */
    STALE_ENTRY_ALONGSIDE_LIVE,
    ;

    companion object {
        /** Owner-facing text, one line: what to do, not what we measured. */
        fun text(hint: TgStaleLinkHint): String = when (hint) {
            LEGACY_EE_ENTRY ->
                "похоже, Telegram стучится ссылкой FakeTLS (ee) из старой версии — удалите этот прокси в Telegram и подключите заново"
            STALE_DD_LINK ->
                "похоже, Telegram стучится старым секретом — замените прокси в Telegram на актуальную ссылку"
            HTTP_CLIENT_STORM ->
                "похоже, на порт TG-прокси приходит HTTP-клиент, а не Telegram"
            STALE_ENTRY_ALONGSIDE_LIVE ->
                "Для корректной работы удалите старые записи прокси в Telegram: Настройки → Данные и память → Настройки прокси"
        }

        /**
         * @param rejectsByReason rejects of the last window by class
         * @param liveSessions sessions that actually carried traffic in the same window
         */
        fun choose(rejectsByReason: Map<TgRejectReason, Int>, liveSessions: Int): TgStaleLinkHint? {
            val total = rejectsByReason.values.sum()
            if (total < MIN_REJECTS) return null
            val tls = rejectsByReason[TgRejectReason.TLS_HELLO] ?: 0
            val http = rejectsByReason[TgRejectReason.HTTP_CLIENT] ?: 0
            val bad = rejectsByReason[TgRejectReason.BAD_INIT] ?: 0
            val dominant = maxOf(tls, http, bad)
            if (dominant * 10 <= total * 6) return null // under two thirds: no clear majority, no guess
            if (liveSessions > 0) {
                // CT-I07-23.13 (supersedes the rc-era silence): traffic flows, so the entry in use
                // works - but old-secret knocks dominate beside it. Name that, with the path.
                // Thresholds are unchanged (MIN_REJECTS and two thirds above).
                return if (dominant == bad) STALE_ENTRY_ALONGSIDE_LIVE else null
            }
            return when (dominant) {
                tls -> LEGACY_EE_ENTRY
                http -> HTTP_CLIENT_STORM
                else -> STALE_DD_LINK
            }
        }

        /** A handful of rejects is normal churn (a client reconnecting); a storm is not. */
        const val MIN_REJECTS = 50
    }
}
