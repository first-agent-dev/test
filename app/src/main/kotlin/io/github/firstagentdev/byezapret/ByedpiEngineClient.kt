package io.github.firstagentdev.byezapret

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.ResultReceiver

/** Explicit control boundary for the selected, one-shot ByeDPI engine process. */
object ByedpiEngineClient {
    const val REVISION = ByedpiCliImporter.ENGINE_REVISION
    const val DEFAULT_LISTENER_PORT = EngineDefaults.DEFAULT_LISTENER_PORT

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralDefaultArguments(): List<String> = EngineDefaults.neutralArguments()

    fun start(context: Context, arguments: List<String>, callback: ResultReceiver, dispatchTicketJson: String? = null) {
        val ticket = dispatchTicketJson?.let(::decodeDispatchTicket)
        if (dispatchTicketJson != null && ticket == null) {
            throw IllegalArgumentException("Invalid pre-dispatch ticket")
        }
        if (ticket != null) {
            if (ticket.commitState != DispatchCommitState.PREPARED || argsDigestOf(arguments) != ticket.argsDigest) {
                throw IllegalArgumentException("Dispatch ticket does not match the effective engine arguments")
            }
            val durable = FileDispatchTicketStore(context.noBackupFilesDir).read()
            if (durable != ticket) {
                throw IllegalStateException("Could not verify the prepared engine dispatch ticket")
            }
        }
        val intent = Intent(context, ByedpiEngineService::class.java)
            .setAction(ByedpiEngineService.ACTION_START)
            .putExtra(ByedpiEngineService.EXTRA_ARGUMENTS, arguments.toTypedArray())
            .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback)
            // :engine is a fresh process after each completed run. Seed its renderer
            // election before startForeground can replace a live VPN/TG shade notice.
            .putExtra(
                ByedpiEngineService.EXTRA_MAIN_RENDERER_ALIVE,
                ContourShadeState.sections.vpnLine != null ||
                    ContourShadeState.sections.tgLine != null ||
                    VpnModeService.isActive || TgRelayService.isActive,
            )
        if (ticket != null) {
            intent.putExtra(ByedpiEngineService.EXTRA_DISPATCH_ID, ticket.dispatchId)
            intent.putExtra(ByedpiEngineService.EXTRA_ARGS_DIGEST, ticket.argsDigest)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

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
        val processes = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val engineProcessName = "${context.packageName}:engine"
        val engineProcessRunning = processes.runningAppProcesses
            ?.any { it.processName == engineProcessName } == true
        if (!engineProcessRunning) {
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
