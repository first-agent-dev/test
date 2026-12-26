package io.github.firstagentdev.byezapret

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject

/**
 * CT-I09-3 (INV11): отчёт о проверке стратегий — человеческим языком, его можно посмотреть на экране и
 * отправить файлом. Чистый Kotlin: ни Android, ни ресурсов.
 *
 * Владелец, 2026-12-25: «сделать возможность экспорта отчёта о проверке, его просмотра».
 *
 * Три правила, которые отчёт обязан соблюдать:
 *  - INV10: не выдавать догадки за факт. Поэтому «что видела проверка» — это счётчики из журнала, а
 *    «наблюдения» — только то, что этих счётчиков касается, без диагноза.
 *  - INV11.11: имя сервера не приговаривается. Имя, не ответившее ни разу, остаётся именем: про него
 *    сказано «не ответило», а не «не работает», и проверка его не выключает.
 *  - INV13.7: если не ответило ни одно имя, отчёт не имеет права сказать «ни одна стратегия не прошла».
 *  - INV13.9 (CT-I07-5.3): универсальная стратегия называется только при WORKS во всех сервисах этой сети.
 */
internal object LabReport {
    const val SHARE_FILE_NAME = "check-report.txt"

    /** Чаще этого к одному имени подряд не ходим молча: об этом стоит сказать владельцу. */

    private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

    /** Null: рассказывать не о чем — проверки не было. */
    fun of(
        report: CheckReport,
        entries: List<StrategyPoolEntry>,
        journal: List<String>,
        now: Long,
        zone: ZoneId = ZoneId.systemDefault(),
    ): String? {
        val status = report.status
        val all = CheckedService.of(report.checks, entries)
        // CT-I07-8.1 (INV13.10, B5/P2): one rule everywhere — only the status network is shown;
        // other networks get one pointer line (otherNetworksNote), not a silent mix. No status:
        // nothing promised one network, so everything is shown.
        val services = if (status == null) all else all.filter { it.network == status.network }
        val seen = seen(status, journal, report.starts[status?.network]?.time)
        if (status == null && services.isEmpty() && seen.isEmpty()) return null
        // CT-I07-16.2 (INV13.14, CZ-15): services measured before the control died survive —
        // the headline says so instead of declaring every kept result unreliable.
        val measured = services.any { it.works.isNotEmpty() || it.passed.isNotEmpty() || it.fails > 0 || it.unclear > 0 }
        val runStartedAt = report.starts[status?.network]?.time ?: 0L
        // CT-I07-17.2 (INV13.15, CZ-16): tables entirely from before this run are named as previous.
        // CT-I07-19.1 (INV13.15, CZ-16): one predicate, one text — the report and the screen share it.
        val previousNote = previousRunNote(services, status?.state, runStartedAt)
        val numbers = entries.withIndex().associate { (at, entry) -> entry.id to at + 1 }
        return listOfNotNull(
            "Отчёт о проверке стратегий",
            head(status, report.starts[status?.network]?.time, numbers, now, zone, measured),
            null,
            conclusion(services, status?.network, status?.state, runStartedAt).takeIf { it.isNotEmpty() }?.joinToString("\n"),
            previousNote,
            null,
            results(services, zone).takeIf { it.isNotEmpty() }?.joinToString("\n"),
            null,
            otherNetworksNote(all, status?.network),
            null,
            whatItSaw(seen).takeIf { it.isNotEmpty() }?.joinToString("\n"),
            null,
            observations(seen).takeIf { it.isNotEmpty() }?.joinToString("\n"),
        ).joinToString("\n")
    }

    /**
     * CT-I07-5.3 (INV13.9, владелец 2026-12-25): вывод по группам выбранных доменов, без иллюзий.
     * Универсальная — только та, что работает (WORKS) в каждом проверенном сервисе ЭТОЙ сети; другой
     * сети результаты не в счёт. Ни одного WORKS — вывода нет: прежние строки уже говорят, что
     * проверить не удалось (INV13.7). Те же строки показывает экран диагностики.
     * CT-I07-18.1 (INV13.9, CZ-13-A, владелец 2026-12-26): слово «универсальная» — только при
     * полном свежем покрытии (каждый показанный сервис измерен в последнем запуске сети);
     * иначе — «во всех проверенных сервисах».
     */
    /**
     * CT-I07-19.1 (INV13.15, CZ-16): the previous-run pointer — shown only when every shown service
     * predates this network's latest run under a state whose headline already distrusts the run.
     * One text for the report file and the diagnostics screen.
     */
    internal fun previousRunNote(
        services: List<CheckedService>,
        state: CheckState?,
        runStartedAt: Long,
    ): String? = if (state != null && runStartedAt > 0 && services.isNotEmpty() &&
        state in listOf(CheckState.NO_CONTROL, CheckState.GOOGLE_SILENT, CheckState.OTHER_VPN, CheckState.INCONCLUSIVE) &&
        services.all { it.time < runStartedAt }
    ) "Ниже — результаты предыдущих запусков в этой сети: текущий запуск ничего не измерил" else null

    internal fun conclusion(
        services: List<CheckedService>,
        network: String?,
        state: CheckState?,
        runStartedAt: Long = 0L,
    ): List<String> {
        // CT-I07-14.2 (INV13.12, adversarial review F2): a headline that calls the results unreliable
        // must not be followed by a universal-strategy conclusion drawn from the kept earlier services.
        if (state == CheckState.NO_CONTROL || state == CheckState.GOOGLE_SILENT || state == CheckState.OTHER_VPN || state == CheckState.INCONCLUSIVE) {
            return emptyList()
        }
        if (network == null) return emptyList()
        val own = services.filter { it.network == network }
        // CT-I07-21.3 (INV11.27/13.9, A1-2): a service that answered directly needs no strategy —
        // it neither claims the universal one nor breaks it with its empty works list.
        val needing = own.filter { !it.directOk }
        if (needing.isEmpty() || needing.all { it.works.isEmpty() }) return emptyList()
        val universal = needing.map { group -> group.works.map { it.first }.toSet() }
            .reduce { acc, next -> acc intersect next }.sorted()
        // CT-I07-18.1 (INV13.9, CZ-13-A): the word "universal" only under full fresh coverage —
        // every shown service was measured in this network's latest run. Partial coverage (a
        // service measured only by an earlier run) says "in all checked services" instead, and
        // the strong "there is none" likewise needs full coverage.
        val fullCoverage = runStartedAt > 0 && own.all { it.time >= runStartedAt }
        val named = universal.joinToString(", ") { "#$it" }
        return when {
            universal.isEmpty() && fullCoverage -> listOf("Вывод", "Универсальной стратегии нет")
            universal.isEmpty() -> listOf("Вывод", "Во всех проверенных сервисах общей стратегии нет")
            fullCoverage -> listOf("Вывод", "Универсальная стратегия: $named")
            else -> listOf("Вывод", "Работает во всех проверенных сервисах: $named")
        }
    }

    /**
     * CT-I07-8.1 (INV13.10): the one honest pointer line — results exist in other networks but are
     * not shown here. Null when nothing is hidden: no status (everything shown) or no others.
     * Storage is not filtered (INV11.8) — not shown is not deleted.
     */
    internal fun otherNetworksNote(services: List<CheckedService>, network: String?): String? {
        if (network == null) return null
        val names = services.filter { it.network != network }.map { LabStatus.networkName(it.network) }.distinct()
        return if (names.isEmpty()) null else "Есть результаты в других сетях: " + names.joinToString(", ")
    }

    private fun head(status: CheckStatus?, startedAt: Long?, numbers: Map<String, Int>, now: Long, zone: ZoneId, measured: Boolean): String? {
        if (status == null) return null
        val end = if (status.state == CheckState.RUNNING && status.isGoing(now)) now else status.updated
        return listOfNotNull(
            "Сеть: ${LabStatus.networkName(status.network)}",
            startedAt?.takeIf { it > 0 }?.let { "Начата: ${time(it, zone)}" },
            startedAt?.takeIf { it > 0 && end >= it }?.let { "Длилась: ${LabStatus.duration(end - it)}" },
            "Итог: ${outcome(status.state, measured)}",
            status.trying?.let { "Последняя стратегия: ${LabStatus.label(it, numbers)}" },
        ).joinToString("\n")
    }

    private fun outcome(state: CheckState, measured: Boolean): String = when (state) {
        CheckState.RUNNING -> "проверка идёт"
        CheckState.DONE -> "проверка закончена"
        CheckState.NO_ANSWER -> "проверить не удалось: ни один сервер не ответил. Это не приговор стратегиям"
        CheckState.NO_ADDRESS -> "проверить не удалось: адреса не отвечают — ни одно имя не откликнулось по TCP. Это не приговор стратегиям"
        CheckState.NO_CONTROL -> if (measured) "интернет пропал во время проверки: измеренные сервисы ниже, остальные не проверены" else "не было интернета, результаты недостоверны"
        CheckState.NETWORK -> "сеть сменилась, проверка остановлена"
        CheckState.TIME -> "проверка шла 20 минут и остановлена, проверены не все сервисы"
        CheckState.STOPPED -> "проверка остановлена"
        CheckState.OTHER_VPN -> "включён другой VPN, результаты недостоверны"
        CheckState.NOTHING_TO_CHECK -> "проверять было нечего: движок не принял ни одной стратегии из списка, либо не выбрано ни одного сервиса"
        CheckState.BROKEN -> "проверка сорвалась, это не остановка с вашей стороны"
        CheckState.GOOGLE_SILENT -> if (measured) "сеть есть, но Google перестал отвечать: измеренные сервисы ниже, остальные не проверены" else "проверить не удалось: сеть есть, но Google не отвечает. Это не приговор стратегиям"
        CheckState.INCONCLUSIVE -> if (measured) "контрольные сайты не ответили так, чтобы доказать, что сеть жива: измеренные сервисы ниже, остальные не проверены" else "проверить не удалось: контрольные сайты не ответили так, чтобы доказать, что сеть жива. Это не приговор стратегиям"
    }

    private fun results(services: List<CheckedService>, zone: ZoneId): List<String> = services.flatMap { checked ->
        fun named(list: List<Pair<Int, Long>>) = list.joinToString(", ") { (number, ms) -> "#$number ($ms мс)" }
        listOfNotNull(
            "${LabStatus.serviceName(checked.service)}, ${LabStatus.networkName(checked.network)}, ${time(checked.time, zone)}",
            "  работают, с них начнёт «Следующая»: ${named(checked.works)}".takeIf { checked.works.isNotEmpty() },
            "  прошли один раз: ${named(checked.passed)}".takeIf { checked.passed.isNotEmpty() },
            "  не открыли сервис: ${checked.fails}".takeIf { checked.fails > 0 },
            "  работает без обхода".takeIf { checked.directOk },
            "  неясно: ${checked.unclear}".takeIf { checked.unclear > 0 && !checked.directOk },
            "  проверить не удалось: ни одна стратегия не дошла до сервиса. Это не приговор стратегиям."
                .takeIf { checked.works.isEmpty() && checked.passed.isEmpty() && checked.fails == 0 && !checked.directOk },
        )
    }.let { if (it.isEmpty()) it else listOf("Результаты") + it }

    /** Один сервер: сколько раз к нему обращались, по каким адресам и чем это кончалось. */
    private class Seen(val host: String, val tries: Int, val ips: List<String>, val outcomes: Map<String, Int>)

    private fun seen(status: CheckStatus?, journal: List<String>, startedAt: Long?): List<Seen> {
        val network = status?.network ?: return emptyList()
        // Прогон не может начаться раньше, чем за MAX_RUN_MS до своей последней записи.
        val from = startedAt?.takeIf { it > 0 } ?: (status.updated - CheckRun.MAX_RUN_MS)
        val own = journal
            .mapNotNull { text -> runCatching { JSONObject(text) }.getOrNull()?.let { it to (ConnectionJournal.timeOf(text) ?: 0L) } }
            .filter { (line, _) -> line.optString("origin") == ConnectionRecord.LAB && line.optString("net") == network }
            .filter { (_, time) -> time >= from }
        return own.groupBy { (line, _) -> line.optString("host") }.map { (host, lines) ->
            val attempts = lines.flatMap { (line, _) ->
                val array = line.optJSONArray("attempts") ?: return@flatMap emptyList()
                (0 until array.length()).map(array::getJSONObject)
            }
            Seen(
                host = host,
                tries = attempts.size,
                ips = attempts.mapNotNull { it.optString("ip", "").ifEmpty { null } }.distinct(),
                // CT-I07-6.3 (INV10.11): an engine refusal is keyed with its code — shown apart.
                outcomes = attempts.groupingBy { attempt ->
                    attempt.optString("outcome").let { wire ->
                        if (attempt.has("engine_code")) "$wire:${attempt.optInt("engine_code")}" else wire
                    }
                }.eachCount().toList()
                    .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first }).toMap(),
            )
        }
    }

    private fun whatItSaw(seen: List<Seen>): List<String> {
        if (seen.isEmpty()) return emptyList()
        return listOf("Что видела проверка") + seen.flatMap { host ->
            listOf(
                "  ${host.host}",
                "    попыток ${host.tries}, ${addresses(host.ips)}",
            ) + host.outcomes.map { (outcome, count) -> "    ${LabStatus.outcomeName(outcome)} — $count" }
        }
    }

    private fun addresses(ips: List<String>): String = when (ips.size) {
        0 -> "адрес неизвестен"
        else -> "адресов ${ips.size}: ${ips.joinToString(", ")}"
    }

    /**
     * Наблюдения, а не приговоры (INV11.11). Ни одно из них не выключает имя и не отменяет стратегию:
     * они существуют, чтобы следующая попытка и будущая автоматика знали, с чем столкнулись.
     */
    private fun observations(seen: List<Seen>): List<String> {
        val lines = seen.mapNotNull { host ->
            val wires = host.outcomes.keys.map { it.substringBefore(":") }
            val nothingAtAll = wires.all { it == "no-tcp" || it == "dns" }
            val engineRefusedOnly = wires.all { it == "engine-refused" }
            when {
                host.tries == 0 -> null
                nothingAtAll -> "${host.host}: ни разу не ответил по TCP за ${host.tries} ${plural(host.tries, "попытку", "попытки", "попыток")}. " +
                    "Имя остаётся в списке: это наблюдение, а не приговор."
                // CT-I07-6.3 (INV10.11): the engine refused every time — the name itself is not judged.
                engineRefusedOnly -> "${host.host}: все попытки закончились отказом движка. " +
                    "Это наблюдение, а не приговор имени."
                else -> null
            }
        }
        return if (lines.isEmpty()) emptyList() else listOf("Наблюдения") + lines.map { "  • $it" }
    }

    private fun time(ms: Long, zone: ZoneId): String = TIME.format(Instant.ofEpochMilli(ms).atZone(zone))

    private fun plural(count: Int, one: String, few: String, many: String): String {
        val hundred = count % 100
        if (hundred in 11..14) return many
        return when (count % 10) {
            1 -> one
            2, 3, 4 -> few
            else -> many
        }
    }
}
