package io.github.firstagentdev.byezapret

/**
 * STEP-I05-5.3 (UX-L1/UX-L2): чистая логика панели стратегий, без Android-зависимостей.
 * MainActivity только читает эти функции — view-код без собственной логики.
 */
internal object StrategyPoolUi {

    /** UX-L1: строка списка = 1-based номер + anchor "#N <sourceLine>" (одна строка, truncate в view). */
    data class Row(val number: Int, val entry: StrategyPoolEntry) {
        val anchor: String
            get() = "#$number ${'$'}{entry.sourceLine}"
    }

    /** UX-L1: строки пула в порядке хранения, нумерация с единицы. */
    fun rowsFrom(entries: List<StrategyPoolEntry>): List<Row> =
        entries.mapIndexed { index, entry -> Row(index + 1, entry) }

    /** UX-L1: индекс активной строки по строке сессии (strategyLine); неизвестна → null. */
    fun activeRow(entries: List<StrategyPoolEntry>, activeLine: String?): Int? {
        val line = activeLine ?: return null
        return entries.indexOfFirst { it.sourceLine == line }.takeIf { it >= 0 }
    }

    /** UX-L1: anchor активной строки для статуса; активной нет → пустая строка. */
    fun statusAnchor(entries: List<StrategyPoolEntry>, activeLine: String?): String =
        activeRow(entries, activeLine)?.let { rowsFrom(entries)[it].anchor } ?: ""

    /** UX-L2: тап по строке → SessionState текущего sourceLine и текущего hostlist; вне диапазона → null. */
    fun stateForTap(
        entries: List<StrategyPoolEntry>,
        index: Int,
        hostlistDomains: List<String>,
    ): SessionState? =
        entries.getOrNull(index)?.let { SessionState(it.sourceLine, hostlistDomains) }

    /** UX-L3: шторка — единственная кнопка перехода; делегирует общий переключатель стратегий. */
    fun requestNextStrategy(next: () -> Unit) = next()
}
