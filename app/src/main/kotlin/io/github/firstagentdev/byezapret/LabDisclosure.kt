package io.github.firstagentdev.byezapret

/**
 * CT-I09-1 (INV11): что проверка стратегий сделает, если нажать кнопку, и сколько это займёт.
 * Владелец, 2026-12-24: «перед запуском проверка писала бы, что именно она сейчас сделает и сколько
 * это займёт». Раньше показывалось одно и то же общее описание, и только пока не было ни одного
 * прогона — то есть почти никогда.
 *
 * Чистый Kotlin: ни Android, ни ресурсов. Строки по-русски, потому что экран русский (V1).
 */
internal object LabDisclosure {
    /**
     * Основа оценки — замер, а не выдумка: журнал владельца 2026-12-24 (E506), LTE, 26 стратегий,
     * один сервис, от первого запроса до «готово» 4 мин 23 с, то есть около 10 с на стратегию на сервис
     * вместе с перепроверкой лучших. Сеть меняется, поэтому обещаем вилку, а не одно число.
     */
    private const val SECONDS_PER_STRATEGY_PER_SERVICE = 10

    /** Больше этого имён в перечислении не нужно: строка должна читаться, а не занимать экран. */
    private const val MAX_NAMED_SERVICES = 4

    /**
     * [checkable] — сколько строк из [strategies] движок действительно примет. Владелец, 2026-12-25:
     * обещание «проверим 5 стратегий» не должно стоять, когда проверять нечего (E509).
     */
    fun of(strategies: Int, services: List<String>, checkable: Int = strategies): String {
        if (services.isEmpty()) return "Сначала выберите сервисы в настройках: проверять нечего."
        if (strategies <= 0) return "В списке нет стратегий: проверять нечего. Добавьте их в настройках."
        if (checkable <= 0) return "Ни одна стратегия списка не подходит движку: проверять нечего."
        // INV12.1: в стандартном списке не больше 30 строк — и обещание не выходит за этот потолок.
        val counted = checkable.coerceAtMost(StrategyPool.MAX_ENTRIES)
        val work = counted.toLong() * services.size * SECONDS_PER_STRATEGY_PER_SERVICE
        val low = (work * 0.7 / 60).toInt().coerceAtLeast(1)
        val high = (work * 2 / 60).toInt().coerceAtLeast(low + 1)
        val named = services.take(MAX_NAMED_SERVICES).joinToString(", ")
        val rest = if (services.size > MAX_NAMED_SERVICES) " и ещё ${services.size - MAX_NAMED_SERVICES}" else ""
        return "Проверим $counted ${plural(counted, "стратегию", "стратегии", "стратегий")} для: $named$rest. " +
            "Займёт примерно $low–$high ${plural(high, "минуту", "минуты", "минут")}, обход в это время продолжает работать. " +
            "Смотреть видео не нужно."
    }

    /** Русское числительное: 1 минуту, 2 минуты, 5 минут. */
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

/**
 * CT-I09-1 (INV11): что стоит в блоке проверки. Владелец видел описание только до первого прогона —
 * то есть один раз за всё время работы приложения, и больше никогда. Теперь оно стоит первым, пока
 * проверка не идёт, независимо от того, были ли прогоны раньше.
 */
internal object LabCheckBody {
    fun of(goes: Boolean, lastResult: String?, disclosure: String): List<String> =
        listOfNotNull(disclosure.takeIf { !goes }, lastResult)
}
