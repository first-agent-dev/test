package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.RankedStrategy
import io.github.firstagentdev.byezapret.RankingSnapshot
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.StrategyPoolEntry
import io.github.firstagentdev.byezapret.StrategyPoolUi
import io.github.firstagentdev.byezapret.StrategyScore
import io.github.firstagentdev.byezapret.StrategySnapshot
import io.github.firstagentdev.byezapret.Workability
import io.github.firstagentdev.byezapret.WSR_PROVENANCE
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * TEST-WSR-L2-04 (WS-R L2 step 4; contracts 2-3): ranking-aware display order is
 * display-only and additive — without a snapshot nothing changes; with one, rows
 * are rank-ordered with badges, taps resolve by entry identity (never by display
 * index), the first-run seed stays the first catalog entry, and list plus status
 * anchor share one display numbering (D1).
 */
class StrategyPoolUiRankingTest {

    private fun entry(id: String, line: String) =
        StrategyPoolEntry(id = id, name = "name-$id", sourceLine = line, provenance = "test")

    private fun ranked(id: String, line: String, score: Double, tier: Int = 0, workability: Workability = Workability.WORKING): RankedStrategy {
        val entry = entry(id, line)
        return RankedStrategy(
            entry = entry,
            score = StrategyScore(
                strategyId = id,
                name = entry.name,
                validRounds = 3,
                candidatePasses = 3,
                neutralPasses = 0,
                passRate = 1.0,
                uplift = 1.0,
                passRateLower = 0.83,
                upliftLower = 0.83,
                score = score,
            ),
            workability = workability,
            tier = tier,
        )
    }

    private fun snapshot(vararg ranked: RankedStrategy): RankingSnapshot =
        RankingSnapshot(createdAtMs = 1L, entries = ranked.toList())

    @Test
    fun withoutRankingRowsAndTapsKeepCatalogSemantics() {
        val entries = listOf(entry("a", "-f-1"), entry("b", "-d1"), entry("c", "-o1"))
        val rows = StrategyPoolUi.rowsFrom(entries)

        assertEquals(rows, StrategyPoolUi.rowsFrom(entries, null))
        assertEquals(listOf(1, 2, 3), rows.map { it.number })
        assertTrue(rows.all { it.badge == null })
        for (i in entries.indices) {
            assertEquals(
                "тап без рейтинга обязан совпадать с каталожной семантикой",
                StrategyPoolUi.stateForTap(entries, i, listOf("d.example")),
                StrategyPoolUi.stateForTapRow(rows, i, listOf("d.example")),
            )
        }
    }

    @Test
    fun rankingOrdersScoredRowsByRankWithUnscoredBelowInCatalogOrder() {
        val entries = listOf(
            entry("pool-b", "-b"),
            entry("custom", "-c"),
            entry("pool-a", "-a"),
            entry("pool-c", "-c2"),
            entry("pool-d", "-d"),
        )
        val ranking = snapshot(
            ranked("pool-a", "-a", 91.7),
            ranked("pool-b", "-b", 41.7, tier = 1),
            ranked("pool-c", "-c2", 0.0, tier = 1, workability = Workability.NOT_WORKING),
            ranked("pool-x", "-stale", 100.0), // устаревший снапшот: id нет в каталоге
            ranked("custom", "-c", 50.0), // custom никогда не ранжируется
        )

        val rows = StrategyPoolUi.rowsFrom(entries, ranking)

        assertEquals(listOf("pool-a", "pool-b", "pool-c", "custom", "pool-d"), rows.map { it.entry.id })
        assertEquals(listOf(1, 2, 3, 4, 5), rows.map { it.number })
        assertEquals("custom и новые записи — ниже, каталожным порядком", listOf(4, 5), rows.drop(3).map { it.number })
        assertTrue("score бейджа сохраняется", kotlin.math.abs(rows[0].badge!!.score - 91.7) < 1e-9)
        assertEquals(Workability.NOT_WORKING, rows[2].badge!!.workability)
        assertNull("неотранжированные строки без бейджа", rows[3].badge)
        assertNull(rows[4].badge)
    }

    @Test
    fun tapResolvesEntryIdentityNotDisplayIndex() {
        // Divergence witness: display order != catalog order. A display-index tap
        // (the old `stateForTap(catalog, displayIndex)`) would resolve entry "pool-b"
        // while the user pressed the "pool-a" row.
        val entries = listOf(entry("pool-b", "-b"), entry("custom", "-c"), entry("pool-a", "-a"))
        val ranking = snapshot(ranked("pool-a", "-a", 91.7))

        val rows = StrategyPoolUi.rowsFrom(entries, ranking)
        val state = StrategyPoolUi.stateForTapRow(rows, 0, listOf("d.example"))

        assertEquals(SessionState("-a", listOf("d.example")), state)
        assertEquals("row 0 must be pool-a's entry, not catalog[0]", entries[2].sourceLine, state!!.strategyLine)
        assertTrue(state.strategyLine != entries[0].sourceLine)
    }

    @Test
    fun firstRunSeedPicksFirstCatalogEntryNotTopScored() {
        val entries = listOf(entry("pool-b", "-b"), entry("pool-a", "-a"))
        val ranking = snapshot(ranked("pool-a", "-a", 91.7))

        val seed = StrategyPoolUi.firstRunSeedEntry(entries)

        assertEquals("сид = первая КАТАЛОЖНАЯ запись, не верх рейтинга", "pool-b", seed!!.id)
        assertNull(StrategyPoolUi.firstRunSeedEntry(emptyList()))
    }

    @Test
    fun activeNumberAndStatusAnchorShareDisplayNumbering() {
        val entries = listOf(entry("pool-b", "-b"), entry("pool-a", "-a"))
        val ranking = snapshot(ranked("pool-a", "-a", 91.7), ranked("pool-b", "-b", 41.7, tier = 1))
        val snapshotView = StrategySnapshot.capture(
            line = "-b",
            hostlistText = "",
            label = "label",
            arguments = emptyList(),
            runId = 7L,
            catalog = entries,
            ranking = ranking,
        )

        assertEquals(2, snapshotView.activeNumber)
        assertEquals("#2 -b", StrategyPoolUi.statusAnchorFor(snapshotView.rows, "-b"))
        assertEquals(snapshotView.activeNumber, snapshotView.rows.indexOfFirst { it.number == snapshotView.activeNumber } + 1)
    }

    @Test
    fun badgeLabelCarriesPointsWorkabilityAndSyntheticProvenance() {
        val label = StrategyPoolUi.badgeLabel(StrategyPoolUi.Badge(91.666666, Workability.WORKING))

        assertTrue("очки с одним знаком: $label", label.contains("91.7 pts"))
        assertTrue(label.contains("WORKING"))
        assertTrue("провенанс обязателен в каждом бейдже", label.contains(WSR_PROVENANCE))
    }
}
