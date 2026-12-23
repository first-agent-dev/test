package io.github.firstagentdev.byezapret

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver

/** Explicit control boundary for the ByeDPI engine process. */
object ByedpiEngineClient {
    const val REVISION = ByedpiCliImporter.ENGINE_REVISION
    const val DEFAULT_LISTENER_PORT = EngineDefaults.DEFAULT_LISTENER_PORT

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralDefaultArguments(): List<String> = EngineDefaults.neutralArguments()

    fun start(context: Context, arguments: List<String>, callback: ResultReceiver, dispatchTicketJson: String? = null) {
        val intent = command(context, ByedpiEngineService.ACTION_START, arguments, callback, dispatchTicketJson)
            // :engine is a fresh process after each completed run. Seed its renderer
            // election before startForeground can replace a live VPN/TG shade notice.
            .putExtra(
                ByedpiEngineService.EXTRA_MAIN_RENDERER_ALIVE,
                ContourShadeState.sections.vpnLine != null ||
                    ContourShadeState.sections.tgLine != null ||
                    VpnModeService.isActive || TgRelayService.isActive,
            )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    /** Another strategy in the running engine. A dead one gets no command: that would start it without a strategy. */
    fun switchTo(context: Context, arguments: List<String>, callback: ResultReceiver, dispatchTicketJson: String) {
        val intent = command(context, ByedpiEngineService.ACTION_SWITCH, arguments, callback, dispatchTicketJson)
        if (isEngineProcessRunning(context)) context.startService(intent)
    }

    private fun command(
        context: Context,
        action: String,
        arguments: List<String>,
        callback: ResultReceiver,
        dispatchTicketJson: String?,
    ): Intent {
        val intent = Intent(context, ByedpiEngineService::class.java)
            .setAction(action)
            .putExtra(ByedpiEngineService.EXTRA_ARGUMENTS, arguments.toTypedArray())
            .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback)
        if (dispatchTicketJson == null) return intent
        val ticket = requireNotNull(decodeDispatchTicket(dispatchTicketJson)) { "Invalid pre-dispatch ticket" }
        require(ticket.commitState == DispatchCommitState.PREPARED && argsDigestOf(arguments) == ticket.argsDigest) {
            "Dispatch ticket does not match the effective engine arguments"
        }
        check(FileDispatchTicketStore(context.noBackupFilesDir).read() == ticket) {
            "Could not verify the prepared engine dispatch ticket"
        }
        return intent.putExtra(ByedpiEngineService.EXTRA_DISPATCH_ID, ticket.dispatchId)
            .putExtra(ByedpiEngineService.EXTRA_ARGS_DIGEST, ticket.argsDigest)
    }

    internal fun isEngineProcessRunning(context: Context): Boolean =
        context.getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.any { it.processName == "${context.packageName}:engine" } == true

    fun stop(context: Context, callback: ResultReceiver, requestId: Long = 0L) {
        context.startService(
            Intent(context, ByedpiEngineService::class.java)
                .setAction(ByedpiEngineService.ACTION_STOP)
                .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback)
                // INV7: the service echoes this request id in every stop acknowledgement,
                // so the caller always receives a correlated fresh acknowledgement.
                .putExtra(ByedpiEngineService.EXTRA_STOP_REQUEST_ID, requestId),
        )
    }

    /** Reads the live service state without starting or stopping the native engine. */
    fun queryStatus(context: Context, callback: ResultReceiver, queryId: Long) {
        if (!isEngineProcessRunning(context)) {
            val outcome = lifecycleOutcomeAfterOwnerExit(
                LifecycleOutcomeStore(context, LifecycleContour.BYEDPI_ENGINE).read(),
            )
            val (code, runId, error) = when (outcome) {
                LifecycleOwnerOutcome.NoPriorRun -> Triple(ByedpiEngineService.RESULT_STOPPED, 0L, null)
                is LifecycleOwnerOutcome.Stopped -> Triple(ByedpiEngineService.RESULT_STOPPED, outcome.runId, null)
                is LifecycleOwnerOutcome.Failed -> Triple(ByedpiEngineService.RESULT_FAILED, outcome.runId ?: 0L, outcome.message)
            }
            callback.send(code, Bundle().apply {
                putLong(ByedpiEngineService.EXTRA_STATUS_QUERY_ID, queryId)
                putLong(ByedpiEngineService.EXTRA_RUN_ID, runId)
                if (error != null) putString(ByedpiEngineService.EXTRA_ERROR, error)
            })
            return
        }
        context.startService(
            Intent(context, ByedpiEngineService::class.java)
                .setAction(ByedpiEngineService.ACTION_STATUS)
                .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback)
                .putExtra(ByedpiEngineService.EXTRA_STATUS_QUERY_ID, queryId),
        )
    }
}
