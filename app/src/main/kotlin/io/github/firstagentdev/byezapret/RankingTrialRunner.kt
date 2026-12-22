package io.github.firstagentdev.byezapret

import java.net.HttpURLConnection
import java.net.URL

/**
 * WS-R paired-trial driver: sequential (`parallelism = 1`), fresh connection
 * per attempt, controls bracketing every candidate trial.
 *
 * Round layout: CONTROL_PRE -> CANDIDATE -> NEUTRAL -> CONTROL_POST.
 * A round is valid only when both controls return 200; invalid rounds are
 * kept in the log with `reason = CONTROL_FAILED` and excluded from scoring.
 *
 * Transport seam (WS-R L2 step 0): the runner targets any fixture/probe endpoint
 * by [baseUrl] string — never a fixture class — so the same runner serves the JVM
 * fixture, the on-device [WsFixtureServer] and later real probes (L3).
 */
internal class RankingTrialRunner(
    private val baseUrl: String,
    private val roundsPerStrategy: Int,
) {

    fun run(entries: List<StrategyPoolEntry>): List<StrategyRun> {
        val runs = ArrayList<StrategyRun>(entries.size)
        for (entry in entries) {
            val rounds = ArrayList<PairedRoundResult>(roundsPerStrategy)
            for (round in 1..roundsPerStrategy) {
                rounds.add(runRound(entry, round))
            }
            runs.add(StrategyRun(entry, rounds))
        }
        return runs
    }

    private fun runRound(entry: StrategyPoolEntry, round: Int): PairedRoundResult {
        val attempts = ArrayList<ProbeAttempt>(4)
        attempts.add(
            fetch(attempts.size + 1, round, "CONTROL_PRE", "control", "/control?round=$round"),
        )
        val candidate = fetch(attempts.size + 1, round, "CANDIDATE", entry.id, "/probe?strategy=${entry.id}")
        attempts.add(candidate)
        val neutral = fetch(
            attempts.size + 1,
            round,
            "NEUTRAL",
            NEUTRAL_STRATEGY_ID,
            "/probe?strategy=$NEUTRAL_STRATEGY_ID",
        )
        attempts.add(neutral)
        attempts.add(
            fetch(attempts.size + 1, round, "CONTROL_POST", "control", "/control?round=$round"),
        )

        val controlsOk = attempts[0].isControlOk && attempts[3].isControlOk
        return PairedRoundResult(
            round = round,
            valid = controlsOk,
            invalidReason = if (controlsOk) null else "CONTROL_FAILED",
            candidatePass = candidate.isProbePass,
            neutralPass = neutral.isProbePass,
            attempts = attempts,
        )
    }

    private fun fetch(seq: Int, round: Int, arm: String, strategyId: String, path: String): ProbeAttempt {
        var status = -1
        var bodyBytes = 0
        try {
            val connection = URL(baseUrl + path).openConnection() as HttpURLConnection
            connection.connectTimeout = 2000
            connection.readTimeout = 2000
            connection.setRequestProperty("Connection", "close")
            status = connection.responseCode
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            if (stream != null) {
                stream.use { bodyBytes = it.readBytes().size }
            }
            connection.disconnect()
        } catch (_: Exception) {
            status = -1
            bodyBytes = 0
        }
        return ProbeAttempt(seq, round, arm, strategyId, status, bodyBytes)
    }
}
