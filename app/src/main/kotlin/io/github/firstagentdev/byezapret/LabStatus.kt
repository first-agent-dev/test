package io.github.firstagentdev.byezapret

/**
 * CT-I09-2 (INV11): что проверка говорит о себе на экране. Чистый Kotlin: ни Android, ни ресурсов.
 *
 * Владелец, 2026-12-25: «расширить вывод информации в статусы проверки, когда она идёт. всё ещё
 * неинформативно». До этого экран показывал одну строку «YouTube: проверено стратегий 5 из 26», хотя
 * проверка уже знала, какая стратегия идёт сейчас, к какому имени она обращается, чем кончилась прошлая
 * попытка и сколько раз подряд имя не ответило: всё это писалось в файл и не показывалось.
 *
 * INV10: ни одна строка не выдаёт догадку за факт — чего проверка не знает, той строки нет.
 * INV11.11: имя сервера не приговаривается. «Не ответило N раз» — наблюдение, а не диагноз, и выключать
 * имя проверка не вправе.
 */
internal object LabStatus {
    const val STARTING = "Начинаем проверку…"
    const val INTERRUPTED = "Проверка прервалась. Можно начать ещё раз."

    /** Меньше двух отказов подряд — обычный шум сети, говорить о нём не о чем (INV10). */
    private const val WORTH_SAYING = 2

    fun of(status: CheckStatus?, startedAt: Long?, now: Long, numbers: Map<String, Int>, measured: Boolean = false): List<String> {
        if (status == null) return emptyList()
        val going = status.state == CheckState.RUNNING && status.isGoing(now)
        val head = when {
            status.state != CheckState.RUNNING -> ended(status.state, measured)
            !status.isGoing(now) -> INTERRUPTED
            status.progress == null -> STARTING
            else -> head(status.progress!!, status.network)
        }
        val detail = if (going) step(status, status.progress, numbers) else listOf("Сеть: ${networkName(status.network)}")
        return listOf(head) + detail + tail(status, startedAt, now, going)
    }

    private fun head(progress: CheckProgress, network: String): String {
        val where = "${serviceName(progress.service)}, ${networkName(network)}"
        return if (progress.confirming) {
            "$where: ещё раз проверяем лучшие"
        } else {
            "$where: проверено стратегий ${progress.done} из ${progress.total}"
        }
    }

    /** То, что происходит прямо сейчас. Каждая строка исчезает, если проверка этого ещё не знает. */
    private fun step(status: CheckStatus, progress: CheckProgress?, numbers: Map<String, Int>): List<String> = listOfNotNull(
        status.trying?.let { "Сейчас проверяем: ${label(it, numbers)}" },
        progress?.name?.let { "Обращаемся к имени: $it" },
        progress?.outcome?.let { "Прошлая попытка: ${outcomeName(it)}" },
        progress?.takeIf { it.done > 0 }?.let { "Ответили: ${it.answered} из ${it.done} проверенных" },
        progress?.takeIf { it.noTcp >= WORTH_SAYING }
            ?.let { "Имя не ответило по TCP ${it.noTcp} раза подряд. Это наблюдение, а не приговор: имя не выключается." },
    )

    private fun tail(status: CheckStatus, startedAt: Long?, now: Long, going: Boolean): List<String> {
        // У идущей проверки конец — сейчас, у законченной — её последняя запись. Иначе «длилась» росло бы вечно.
        val end = if (going) now else status.updated
        val spent = startedAt?.takeIf { it > 0 && end >= it }?.let { duration(end - it) }
        return listOfNotNull(
            spent?.let { if (going) "Идёт $it" else "Длилась $it" },
            "Пропущено из-за сбоев: ${status.skipped.size}".takeIf { status.skipped.isNotEmpty() },
        )
    }

    // CT-I07-16.2 (INV13.14, CZ-15): with services measured in this run kept, the headline must
    // not claim the check showed nothing.
    private fun ended(state: CheckState, measured: Boolean): String = when (state) {
        CheckState.RUNNING -> INTERRUPTED
        CheckState.DONE -> "Проверка закончена."
        // INV13.7: «ни одна не помогла» говорим, только когда их правда пробовали.
        CheckState.NO_ANSWER -> "Проверить не удалось: ни один сервер не ответил. Это не приговор стратегиям. Повторите через 15 минут."
        CheckState.NO_ADDRESS -> "Адреса не отвечают: ни одно имя не откликнулось по TCP. Это не приговор стратегиям. Повторите через 15 минут."
        CheckState.NO_CONTROL -> if (measured) "Интернет пропал во время проверки: измеренные сервисы сохранены, остальные не проверены." else "Нет интернета: проверка ничего не показала."
        CheckState.NETWORK -> "Сеть сменилась, проверка остановлена."
        CheckState.TIME -> "Проверка шла 20 минут и остановлена, проверены не все сервисы."
        CheckState.STOPPED -> "Проверка остановлена."
        CheckState.OTHER_VPN -> "Включён другой VPN: проверка прошла бы через него и ничего не показала. Выключите его и повторите."
        CheckState.NOTHING_TO_CHECK -> "Проверять было нечего: движок не принял ни одной стратегии из списка, либо не выбрано ни одного сервиса."
        CheckState.BROKEN -> "Проверка сорвалась. Это не остановка с вашей стороны. Можно начать ещё раз."
        CheckState.GOOGLE_SILENT -> if (measured) "Сеть есть, но Google перестал отвечать: измеренные сервисы сохранены, остальные не проверены. Повторите через 15 минут." else "Сеть есть, но Google не отвечает: проверка не показала ничего о стратегиях. Повторите через 15 минут."
        CheckState.INCONCLUSIVE -> if (measured) "Контрольные сайты перестали отвечать так, чтобы доказать, что сеть жива: измеренные сервисы сохранены, остальные не проверены." else "Контрольные сайты не ответили так, чтобы доказать, что сеть жива: проверка не показала ничего о стратегиях."
    }

    /** INV12.7: в диагностике номер из главного списка, а не id. id остаётся, если номера уже нет. */
    fun label(strategyId: String, numbers: Map<String, Int>): String = numbers[strategyId]?.let { "#$it" } ?: strategyId

    fun networkName(network: String): String = when (network) {
        "wifi" -> "Wi-Fi"
        "cellular" -> "LTE"
        else -> "другая сеть"
    }

    fun serviceName(id: String): String = DomainSetDefaults.groups().firstOrNull { it.id == id }?.name ?: id

    /** Исход попытки словами. Формулировки называют только то, что видно из соединения (INV10). */
    fun outcomeName(wire: String): String {
        // CT-I07-6.3 (INV10.11): a label may carry the engine's code after ':' — words stay apart.
        val code = wire.substringAfter(":", "").toIntOrNull()
        return when (wire.substringBefore(":")) {
            "ok" -> "ответ получен"
            "dns" -> "имя не найдено"
            "no-tcp" -> "соединение по TCP не установилось"
            "engine-refused" -> if (code != null) "движок отказал (код $code)" else "движок отказал"
            "hello-lost" -> "приветствие ушло, ответа нет"
            "silent" -> "сервер промолчал"
            "no-reply" -> "ответа нет"
            "reset" -> "соединение сброшено"
            "alert" -> "сервер отказал"
            "not-tls" -> "ответ не похож на TLS"
            "cancelled" -> "отменено"
            else -> "неизвестно"
        }
    }

    fun duration(ms: Long): String {
        val seconds = ms.coerceAtLeast(0) / 1000
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return when {
            hours > 0 -> "$hours ч $minutes мин"
            minutes > 0 -> "$minutes мин ${seconds % 60} с"
            else -> "$seconds с"
        }
    }
}
