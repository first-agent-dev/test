package dev.firstagent.androidbypass.acceptance

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * CT-I09-3 / INV12.7 (I09-3): слой диагностики WS-R удалён целиком.
 *
 * Владелец 2026-12-24: «WS-R - убираем. это старый слой диагностики, что более не будет
 * использоваться. аккуратно отключи его и удали вместе с кнопками.»
 *
 * Он не просто занимал экран диагностики. В отладочной сборке снимок WS-R переупорядочивал и
 * перенумеровывал главный список (MainActivity.currentRanking → StrategySnapshot.ranking →
 * StrategyPoolUi.rowsFrom), из-за чего «#4» в главном окне и «#4» в диагностике оказывались разными
 * строками. Это и была «странная нумерация» из E506. Удаление слоя закрывает её навсегда.
 */
class WsRankingRemovedTest {
    private fun appFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        val fromAppModule = File("..", relativePath)
        if (fromAppModule.exists()) return fromAppModule
        error("Could not locate $relativePath from ${File(".").absolutePath}")
    }

    private val mainDir = "app/src/main/kotlin/io/github/firstagentdev/byezapret"

    /** Every file of the layer, by name. None of them may survive. */
    @Test
    fun noFileOfTheLayerIsLeft() {
        val gone = listOf(
            "WsFixtureServer.kt", "WsRankingEntryUi.kt", "WsRankingRun.kt", "WsRankingWiring.kt",
            "RankingGroundTruthServer.kt", "RankingReport.kt", "RankingRunController.kt",
            "RankingSkeleton.kt", "RankingSnapshotStore.kt", "RankingTrialRunner.kt",
            "GroundTruthOracle.kt", "RealProbeRun.kt", "RealProbeReport.kt", "RealProbeRunAction.kt",
            "ProbeCatalog.kt", "ProbeFetcher.kt", "ProbeTargetProfile.kt", "ProbeOutcomeClassifier.kt",
        )
        val left = gone.filter { File(mainDir, it).exists() }
        assertEquals("these WS-R files are still there", emptyList<String>(), left)
    }

    /** And no word of it anywhere in the production sources — R5: ghosts die with their feature. */
    @Test
    fun noProductionSourceMentionsIt() {
        val dir = File(mainDir)
        val guilty = dir.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".kt") }
            .filter { file -> listOf("WsRanking", "RankingSnapshot", "RankingRun", "WsFixture", "GroundTruth", "RealProbe", "ProbeCatalog", "ProbeFetcher", "ProbeTargetProfile", "ProbeOutcomeClassifier", "currentRanking", "ranking").any { it in file.readText() } }
            .map { it.name }
        assertEquals("these production sources still speak about WS-R", emptyList<String>(), guilty)
    }

    /** Its buttons and statuses are gone from the diagnostics screen. */
    @Test
    fun noButtonOfItIsLeftOnTheDiagnosticsScreen() {
        val layout = appFile("app/src/main/res/layout/activity_diagnostics.xml").readText()
        val strings = appFile("app/src/main/res/values/strings.xml").readText()
        for (ghost in listOf("diagnostics_wsr_status", "diagnostics_wsr_run_button", "diagnostics_wsr_share_button", "diagnostics_wsr_real_status", "diagnostics_wsr_real_network_button", "diagnostics_wsr_real_neutral_button", "diagnostics_wsr_real_strategy_button", "diagnostics_wsr_real_share_button")) {
            assertFalse("$ghost is still on the diagnostics screen", ghost in layout)
        }
        assertFalse("no WS-R string is left", "diagnostics_wsr" in strings)
        assertFalse("and no WS-R wording is left", "WS-R" in strings)
        val activity = appFile("$mainDir/DiagnosticsActivity.kt").readText()
        for (ghost in listOf("WsRankingEntryUi", "wsrEntry", "ws-r-run-")) {
            assertFalse("$ghost is still in DiagnosticsActivity", ghost in activity)
        }
    }

    /**
     * The numbering invariant, INV12.7: the main list is numbered by the catalog and by nothing else.
     * With WS-R gone there is no snapshot left that could reorder it, so list, shade and diagnostics
     * can never disagree about what «#4» is.
     */
    @Test
    fun theListIsNumberedByTheCatalogAndNothingElse() {
        val source = appFile("$mainDir/StrategyPoolUi.kt").readText()
        assertFalse("rowsFrom no longer takes a ranking", "ranking" in source)
        val snapshot = appFile("$mainDir/StrategySnapshot.kt").readText()
        assertFalse("the snapshot no longer carries a ranking", "ranking" in snapshot)
        val rows = appFile("$mainDir/MainActivity.kt").readText()
        assertFalse("MainActivity no longer reads a ranking", "currentRanking" in rows)
    }

    /** The row numbering still comes out one-based and in catalog order. */
    @Test
    fun rowsAreStillNumberedFromOneInCatalogOrder() {
        val entries = listOf("-a", "-b", "-c").mapIndexed { at, line ->
            io.github.firstagentdev.byezapret.StrategyPoolEntry(id = "pool-9$at", name = "строка $at", sourceLine = line, provenance = "STANDARD")
        }
        val rows = io.github.firstagentdev.byezapret.StrategyPoolUi.rowsFrom(entries)
        assertEquals(listOf(1, 2, 3), rows.map { it.number })
        assertEquals(listOf("-a", "-b", "-c"), rows.map { it.entry.sourceLine })
        assertTrue("anchors still carry the number", rows.all { it.anchor.startsWith("#") })
    }
}
