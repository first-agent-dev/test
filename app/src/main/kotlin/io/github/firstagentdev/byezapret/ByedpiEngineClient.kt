package io.github.firstagentdev.byezapret

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.ResultReceiver

/** Explicit control boundary for the selected, one-shot ByeDPI engine process. */
object ByedpiEngineClient {
    const val REVISION = ByedpiCliImporter.ENGINE_REVISION
    const val DEFAULT_LISTENER_PORT = 1080

    /** The visible neutral-default profile: no desync operations, loopback SOCKS5 listener only. */
    fun neutralDefaultArguments(): List<String> = listOf(
        "--ip", "127.0.0.1",
        "--port", DEFAULT_LISTENER_PORT.toString(),
    )

    fun start(context: Context, arguments: List<String>, callback: ResultReceiver) {
        val intent = Intent(context, ByedpiEngineService::class.java)
            .setAction(ByedpiEngineService.ACTION_START)
            .putExtra(ByedpiEngineService.EXTRA_ARGUMENTS, arguments.toTypedArray())
            .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    fun stop(context: Context, callback: ResultReceiver) {
        context.startService(
            Intent(context, ByedpiEngineService::class.java)
                .setAction(ByedpiEngineService.ACTION_STOP)
                .putExtra(ByedpiEngineService.EXTRA_CALLBACK, callback),
        )
    }
}
