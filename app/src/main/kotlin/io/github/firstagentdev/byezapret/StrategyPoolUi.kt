package io.github.firstagentdev.byezapret

/**
 * STEP-I05-5.3 (UX-L1/UX-L2): чистая логика панели стратегий, без Android-зависимостей.
 * MainActivity только читает эти функции — view-код без собственной логики.
 *
 * I09-3 (CT-I09-3 / INV12.7): порядок списка — всегда порядок каталога, и ничто его больше не
 * меняет. Раньше сюда приходил снимок WS-R и в отладочной сборке переупорядочивал строки, из-за
 * чего «#4» в главном окне и «#4» в диагностике были разными строками. Слой удалён, и разойтись
 * нумерации больше негде.
 */
internal object StrategyPoolUi {

    /** UX-L1: строка списка = 1-based номер + anchor "#N <sourceLine>" (одна строка, truncate в view). */
    data class Row(
        val number: Int,
        val entry: StrategyPoolEntry,
        /** CT-I07-2.6: the heading to show above this row; null when the row continues its group. */
        val opensMethod: StrategyMethod? = null,
    ) {
        val anchor: String
            get() = "#$number " + entry.sourceLine
    }

    /** UX-L1: строки пула в порядке хранения, нумерация с единицы. Порядок задаёт только каталог. */
    fun rowsFrom(entries: List<StrategyPoolEntry>): List<Row> {
        val methods = entries.map { StrategyPool.methodOf(it.sourceLine) }
        return entries.mapIndexed { index, entry ->
            Row(index + 1, entry, opensMethod = methods[index].takeIf { it != methods.getOrNull(index - 1) })
        }
    }

    /** UX-L1: индекс активной строки по строке сессии (strategyLine); неизвестна → null. */
    fun activeRow(entries: List<StrategyPoolEntry>, activeLine: String?): Int? {
        val line = activeLine ?: return null
        return entries.indexOfFirst { it.sourceLine == line }.takeIf { it >= 0 }
    }

    /** Display-position variant of [activeRow]: index in the shown rows. */
    fun activeRowIn(rows: List<Row>, activeLine: String?): Int? {
        val line = activeLine ?: return null
        return rows.indexOfFirst { it.entry.sourceLine == line }.takeIf { it >= 0 }
    }

    /** UX-L1: anchor активной строки для статуса; активной нет → пустая строка. */
    fun statusAnchor(entries: List<StrategyPoolEntry>, activeLine: String?): String =
        activeRow(entries, activeLine)?.let { rowsFrom(entries)[it].anchor } ?: ""

    // I09-2 (CT-I09-2): statusAnchorFor убран — он собирал строку «Активна: #N …», которой
    // владелец просил на экране настроек не показывать. Нумерация списка и шторки от него не зависела.

    /** UX-L2: тап по строке → SessionState текущего sourceLine и текущего hostlist; вне диазона → null. */
    fun stateForTap(
        entries: List<StrategyPoolEntry>,
        index: Int,
        hostlistDomains: List<String>,
    ): SessionState? =
        entries.getOrNull(index)?.let { SessionState(it.sourceLine, hostlistDomains) }

    /**
     * Tap identity: resolve the tapped row to its entry. Rows are always in catalog order now,
     * but the tap still goes through the row's own entry rather than an index into the catalog.
     */
    fun stateForTapRow(
        rows: List<Row>,
        index: Int,
        hostlistDomains: List<String>,
    ): SessionState? =
        rows.getOrNull(index)?.let { SessionState(it.entry.sourceLine, hostlistDomains) }

    /**
     * First-run seed: the first CATALOG entry (UX contract «first-run works immediately»).
     */
    fun firstRunSeedEntry(entries: List<StrategyPoolEntry>): StrategyPoolEntry? =
        entries.firstOrNull()

    /** UX-L3: шторка — единственная кнопка перехода; делегирует общий переключатель стратегий. */
    fun requestNextStrategy(next: () -> Unit) = next()
}
