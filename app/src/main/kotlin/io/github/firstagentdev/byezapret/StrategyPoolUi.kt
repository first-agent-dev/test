package io.github.firstagentdev.byezapret

import java.util.Locale

/**
 * STEP-I05-5.3 (UX-L1/UX-L2): чистая логика панели стратегий, без Android-зависимостей.
 * MainActivity только читает эти функции — view-код без собственной логики.
 *
 * WS-R L2 (TEST-WSR-L2-04, contracts 2-3): ranking-aware display order is additive —
 * without a [RankingSnapshot] the rows, anchors and taps keep exact catalog semantics.
 * With a snapshot, scored rows display in rank order (badge on each), unscored rows
 * (customs, new entries) stay below in catalog order, and EVERY tap resolves by row
 * entry identity — never by display index into the catalog.
 */
internal object StrategyPoolUi {

    /** WS-R synthetic-run badge for one displayed row (display-only evidence). */
    data class Badge(val score: Double, val workability: Workability)

    /** UX-L1: строка списка = 1-based номер + anchor "#N <sourceLine>" (одна строка, truncate в view). */
    data class Row(
        val number: Int,
        val entry: StrategyPoolEntry,
        val badge: Badge? = null,
        /** CT-I07-2.6: the heading to show above this row; null when the row continues its group. */
        val opensMethod: StrategyMethod? = null,
    ) {
        val anchor: String
            get() = "#$number " + entry.sourceLine
    }

    /**
     * UX-L1: строки пула в порядке хранения, нумерация с единицы.
     * WS-R: with [ranking] the display order is rank order (score desc, tie-band from
     * the scorer) for scored entries, then unscored entries in catalog order; every
     * catalog entry appears exactly once.
     */
    fun rowsFrom(entries: List<StrategyPoolEntry>, ranking: RankingSnapshot? = null): List<Row> {
        if (ranking == null) {
            val methods = entries.map { StrategyPool.methodOf(it.sourceLine) }
            return entries.mapIndexed { index, entry ->
                Row(index + 1, entry, opensMethod = methods[index].takeIf { it != methods.getOrNull(index - 1) })
            }
        }
        val usedIndexes = HashSet<Int>()
        val ordered = ArrayList<Row>(entries.size)
        for (ranked in ranking.entries) {
            if (ranked.entry.id == STRATEGY_ID_CUSTOM) continue
            val index = entries.indices.firstOrNull {
                it !in usedIndexes && entries[it].id == ranked.entry.id
            } ?: continue
            usedIndexes.add(index)
            ordered.add(Row(0, entries[index], Badge(ranked.score.score, ranked.workability)))
        }
        for (index in entries.indices) {
            if (index !in usedIndexes) ordered.add(Row(0, entries[index]))
        }
        return ordered.mapIndexed { index, row -> row.copy(number = index + 1) }
    }

    /** UX-L1: индекс активной строки по строке сессии (strategyLine); неизвестна → null. */
    fun activeRow(entries: List<StrategyPoolEntry>, activeLine: String?): Int? {
        val line = activeLine ?: return null
        return entries.indexOfFirst { it.sourceLine == line }.takeIf { it >= 0 }
    }

    /** Display-position variant of [activeRow] (WS-R contract 3): index in the shown rows. */
    fun activeRowIn(rows: List<Row>, activeLine: String?): Int? {
        val line = activeLine ?: return null
        return rows.indexOfFirst { it.entry.sourceLine == line }.takeIf { it >= 0 }
    }

    /** UX-L1: anchor активной строки для статуса; активной нет → пустая строка. */
    fun statusAnchor(entries: List<StrategyPoolEntry>, activeLine: String?): String =
        activeRow(entries, activeLine)?.let { rowsFrom(entries)[it].anchor } ?: ""

    /** Display-position variant of [statusAnchor] (D1: one numbering for list and shade). */
    fun statusAnchorFor(rows: List<Row>, activeLine: String?): String =
        activeRowIn(rows, activeLine)?.let { rows[it].anchor } ?: ""

    /** UX-L2: тап по строке → SessionState текущего sourceLine и текущего hostlist; вне диазона → null. */
    fun stateForTap(
        entries: List<StrategyPoolEntry>,
        index: Int,
        hostlistDomains: List<String>,
    ): SessionState? =
        entries.getOrNull(index)?.let { SessionState(it.sourceLine, hostlistDomains) }

    /**
     * WS-R contract 2 (tap identity): resolve the tapped DISPLAY row to its entry —
     * never `catalog[displayIndex]`. `onPoolRowTap(row.number - 1)` semantics preserved
     * at the call site, correctness restored here.
     */
    fun stateForTapRow(
        rows: List<Row>,
        index: Int,
        hostlistDomains: List<String>,
    ): SessionState? =
        rows.getOrNull(index)?.let { SessionState(it.entry.sourceLine, hostlistDomains) }

    /**
     * WS-R contract 2 (first-run seed): the first CATALOG entry, never the top-scored
     * display row (UX contract «first-run works immediately», MainActivity.kt:1096-1102).
     */
    fun firstRunSeedEntry(entries: List<StrategyPoolEntry>): StrategyPoolEntry? =
        entries.firstOrNull()

    /**
     * SSOT producer of the WS-R badge label (TEST-WSR-L2-05): points, workability and
     * the mandatory synthetic provenance marker. UI never builds this text itself.
     */
    fun badgeLabel(badge: Badge): String =
        " [" + String.format(Locale.US, "%.1f", badge.score) + " pts " +
            badge.workability + " " + WSR_PROVENANCE + "]"

    /** UX-L3: шторка — единственная кнопка перехода; делегирует общий переключатель стратегий. */
    fun requestNextStrategy(next: () -> Unit) = next()
}
