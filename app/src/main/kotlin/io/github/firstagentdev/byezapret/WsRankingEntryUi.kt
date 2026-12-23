package io.github.firstagentdev.byezapret

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import java.io.File

/**
 * WS-R diagnostics entry surface (L2 synthetic vitrine + L3 real probe runs):
 * render + forward only — the Activity delegates here (CT-I06-1.7 Views-layer cap).
 *
 * Debug entry (contract 7): hidden entirely outside DEBUG builds (ADR-0001:644).
 * One controller slot gives single-flight across both run kinds (Busy rejects the
 * second tap). Real runs use their own status surface and REAL (probe catalog)
 * provenance labels (V-05: SYNTHETIC claims stay on the synthetic surface).
 */
internal class WsRankingEntryUi(
    private val activity: Activity,
) {
    private var controller: RankingRunController? = null
    private var syntheticLogText: String? = null
    private var realSelection: RealRunSelection = RealRunSelection()
    private var realLogText: String? = null
    private var realLogSeq: Int? = null

    fun attach(savedInstanceState: Bundle?) {
        realSelection = RealRunSelection(
            network = runCatching {
                ProbeNetwork.valueOf(savedInstanceState?.getString(STATE_REAL_NETWORK) ?: "")
            }.getOrDefault(ProbeNetwork.WIFI),
        )
        setupWsRankingEntry()
    }

    private fun setupWsRankingEntry() {
        val runButton = activity.findViewById<Button>(R.id.diagnostics_wsr_run_button)
        val shareButton = activity.findViewById<Button>(R.id.diagnostics_wsr_share_button)
        val statusView = activity.findViewById<TextView>(R.id.diagnostics_wsr_status)
        val realStatusView = activity.findViewById<TextView>(R.id.diagnostics_wsr_real_status)
        val realNetworkButton = activity.findViewById<Button>(R.id.diagnostics_wsr_real_network_button)
        val realNeutralButton = activity.findViewById<Button>(R.id.diagnostics_wsr_real_neutral_button)
        val realStrategyButton = activity.findViewById<Button>(R.id.diagnostics_wsr_real_strategy_button)
        val realShareButton = activity.findViewById<Button>(R.id.diagnostics_wsr_real_share_button)
        if (!BuildConfig.DEBUG) {
            runButton.visibility = View.GONE
            shareButton.visibility = View.GONE
            statusView.visibility = View.GONE
            realStatusView.visibility = View.GONE
            realNetworkButton.visibility = View.GONE
            realNeutralButton.visibility = View.GONE
            realStrategyButton.visibility = View.GONE
            realShareButton.visibility = View.GONE
            return
        }
        shareButton.visibility = View.GONE
        runButton.setOnClickListener { onWsrRunTap() }
        shareButton.setOnClickListener { onWsrShareTap() }
        realShareButton.visibility = View.GONE
        realNetworkButton.setOnClickListener {
            realSelection = realSelection.toggledNetwork()
            renderWsrRealNetworkLabel()
        }
        realNeutralButton.setOnClickListener { onWsrRealRunTap(RealRunMode.NEUTRAL_FLAG) }
        realStrategyButton.setOnClickListener { onWsrRealRunTap(RealRunMode.STRATEGY) }
        realShareButton.setOnClickListener { onWsrRealShareTap() }
        renderWsrRealNetworkLabel()
    }

    /** One run-owner slot: a running controller rejects with Busy (single-flight). */
    private fun controllerSlot(factory: () -> RankingRunController): RankingRunController {
        val existing = controller
        if (existing != null && existing.state is RankingRunState.Running) return existing
        return factory().also { controller = it }
    }

    private fun onWsrRunTap() {
        val controller = controllerSlot {
            WsRankingWiring.newController(activity) { state -> renderWsrState(state) }
        }
        when (val start = controller.start()) {
            is RankingStartResult.Busy ->
                activity.findViewById<TextView>(R.id.diagnostics_wsr_status).text =
                    activity.getString(R.string.diagnostics_wsr_busy)
            is RankingStartResult.Accepted -> Unit
        }
    }

    private fun renderWsrState(state: RankingRunState) {
        val statusView = activity.findViewById<TextView>(R.id.diagnostics_wsr_status)
        val shareButton = activity.findViewById<Button>(R.id.diagnostics_wsr_share_button)
        when (state) {
            RankingRunState.Idle -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_idle)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Running -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_running)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Done -> {
                val logFile = File(activity.filesDir, "ws-r/ws-r-run-${state.logSeq}.log")
                syntheticLogText = runCatching { logFile.readText(Charsets.UTF_8) }.getOrNull()
                statusView.text = activity.getString(R.string.diagnostics_wsr_done, state.logSeq, state.entryCount)
                shareButton.visibility = if (syntheticLogText == null) View.GONE else View.VISIBLE
            }
            is RankingRunState.Failed -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_failed, state.reason)
                shareButton.visibility = View.GONE
            }
        }
    }

    private fun abortReasonText(reason: String, detail: String?): String = when (reason) {
        "ENGINE_LISTENER_UNREACHABLE" ->
            activity.getString(R.string.diagnostics_wsr_real_abort_engine_unreachable, detail ?: "?")
        "CAPTIVE_PORTAL_SUSPECT" ->
            activity.getString(R.string.diagnostics_wsr_real_abort_captive)
        "CONTROL_CATALOG_UNSTABLE" ->
            activity.getString(R.string.diagnostics_wsr_real_abort_unstable)
        else -> reason
    }

    private fun onWsrShareTap() {
        val text = syntheticLogText ?: return
        val logSeq = (controller?.state as? RankingRunState.Done)?.logSeq ?: return
        val intent = DiagnosticsExportActions.createPlainShareIntent(
            context = activity,
            fileName = "ws-r-run-$logSeq.log",
            text = text,
            clipLabel = "WS-R log",
        ) ?: return
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.diagnostics_wsr_share_button)))
    }

    private fun onWsrRealRunTap(mode: RealRunMode) {
        val controller = controllerSlot {
            WsRankingWiring.newRealController(activity, mode, realSelection.network) { state ->
                renderWsrRealState(state)
            }
        }
        when (val start = controller.start()) {
            is RankingStartResult.Busy ->
                activity.findViewById<TextView>(R.id.diagnostics_wsr_real_status).text =
                    activity.getString(R.string.diagnostics_wsr_real_busy)
            is RankingStartResult.Accepted -> Unit
        }
    }

    private fun renderWsrRealNetworkLabel() {
        activity.findViewById<Button>(R.id.diagnostics_wsr_real_network_button).text = activity.getString(
            if (realSelection.network == ProbeNetwork.WIFI) {
                R.string.diagnostics_wsr_real_network_wifi
            } else {
                R.string.diagnostics_wsr_real_network_lte
            },
        )
    }

    private fun renderWsrRealState(state: RankingRunState) {
        val statusView = activity.findViewById<TextView>(R.id.diagnostics_wsr_real_status)
        val shareButton = activity.findViewById<Button>(R.id.diagnostics_wsr_real_share_button)
        when (state) {
            RankingRunState.Idle -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_real_idle)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Running -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_real_running)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Done -> {
                val logFile = File(activity.filesDir, "ws-r/ws-r-run-${state.logSeq}.log")
                realLogText = runCatching { logFile.readText(Charsets.UTF_8) }.getOrNull()
                realLogSeq = state.logSeq
                statusView.text = if (state.abortedReason != null) {
                    // WS-R-ADV-7: an aborted run must never present itself as «Готово».
                    activity.getString(
                        R.string.diagnostics_wsr_real_aborted,
                        abortReasonText(state.abortedReason, state.abortedDetail),
                        state.logSeq,
                    )
                } else {
                    activity.getString(R.string.diagnostics_wsr_real_done, state.logSeq, state.entryCount)
                }
                shareButton.visibility = if (realLogText == null) View.GONE else View.VISIBLE
            }
            is RankingRunState.Failed -> {
                statusView.text = activity.getString(R.string.diagnostics_wsr_real_failed, state.reason)
                shareButton.visibility = View.GONE
            }
        }
    }

    private fun onWsrRealShareTap() {
        val text = realLogText ?: return
        val logSeq = realLogSeq ?: return
        val intent = DiagnosticsExportActions.createPlainShareIntent(
            context = activity,
            fileName = "ws-r-run-$logSeq.log",
            text = text,
            clipLabel = "WS-R real log",
        ) ?: return
        activity.startActivity(Intent.createChooser(intent, activity.getString(R.string.diagnostics_wsr_real_share_button)))
    }

    fun cancel() {
        controller?.cancel()
    }

    fun saveState(outState: Bundle) {
        outState.putString(STATE_REAL_NETWORK, realSelection.network.name)
    }
}

private const val STATE_REAL_NETWORK: String = "wsr_real_network"
