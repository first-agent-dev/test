package io.github.firstagentdev.byezapret

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.ResultReceiver
import android.util.Log
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** One-shot parse-only validator. The isolated process is killed after every response. */
class ByedpiValidatorService : Service() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-validator").apply { isDaemon = true }
    }
    private val requestConsumed = AtomicBoolean(false)
    private val terminalizing = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val callback = intent?.parcelableResultReceiver(EXTRA_CALLBACK)
        val arguments = intent?.getStringArrayExtra(EXTRA_ARGUMENTS)
        if (intent?.action != ACTION_VALIDATE || callback == null || arguments == null ||
            arguments.isEmpty() || !requestConsumed.compareAndSet(false, true)
        ) {
            Log.w(TAG, "Rejected invalid or duplicate validator request")
            terminalizing.set(true)
            try {
                // Stop this start id before replying, so a serialized next request cannot race
                // with the intentional process exit and trigger an automatic service restart.
                stopSelfResult(startId)
                callback?.send(RESULT_INVALID_REQUEST, Bundle().apply {
                    putString(EXTRA_ERROR, "Некорректный или повторный запрос native-валидации")
                    putInt(EXTRA_PROCESS_ID, Process.myPid())
                    putString(EXTRA_PROCESS_INSTANCE_ID, PROCESS_INSTANCE_ID)
                })
            } finally {
                terminateProcess()
            }
            return START_NOT_STICKY
        }

        Log.i(TAG, "Starting parse-only validation with ${arguments.size} arguments")
        executor.execute {
            Log.i(TAG, "Calling native parser")
            val result = runCatching {
                require(arguments.size <= MAX_ARGUMENTS) { "Слишком много native-аргументов" }
                require(arguments.sumOf(String::length) <= MAX_ARGUMENT_CHARS) { "Native-аргументы слишком длинные" }
                require(arguments.all { it.isNotEmpty() && '\u0000' !in it }) { "Пустой или недопустимый аргумент" }
                ByedpiNativeBridge.nativeValidate(arguments)
            }
            val nativeStatus = result.getOrNull()
            val response = Bundle().apply {
                putInt(EXTRA_PROCESS_ID, Process.myPid())
                putString(EXTRA_PROCESS_INSTANCE_ID, PROCESS_INSTANCE_ID)
                if (result.isFailure) {
                    putString(EXTRA_ERROR, result.exceptionOrNull()?.message ?: "Ошибка native-валидации")
                } else if (nativeStatus != 0) {
                    putString(EXTRA_ERROR, "ByeDPI отклонил конфигурацию (код $nativeStatus)")
                }
            }
            val responseCode = when {
                nativeStatus == 0 -> RESULT_ACCEPTED
                result.exceptionOrNull() is IllegalArgumentException -> RESULT_REJECTED
                result.isFailure -> RESULT_FAILED
                else -> RESULT_REJECTED
            }
            Log.i(TAG, "Native validation returned status=$nativeStatus failure=${result.isFailure}; response=$responseCode")
            val finalized = mainHandler.post {
                terminalizing.set(true)
                try {
                    // Deliver the result first: stopping an isolated service can make Android
                    // kill its process immediately. Keep reply + stop in one main-thread turn so
                    // the client receives the callback before this intentional process exit.
                    callback.send(responseCode, response)
                    Log.i(TAG, "ResultReceiver send returned for response=$responseCode")
                    stopSelfResult(startId)
                } finally {
                    terminateProcess()
                }
            }
            if (!finalized) terminateProcess()
        }
        return START_NOT_STICKY
    }

    private fun terminateProcess() {
        // Process isolation is the reset mechanism: never reuse parser/getopt globals.
        Process.killProcess(Process.myPid())
    }

    override fun onDestroy() {
        val processId = Process.myPid()
        executor.shutdownNow()
        super.onDestroy()
        // A timed-out or externally stopped JNI parse must not leave parser state alive. During
        // normal terminalization the worker sends its callback and performs the explicit kill.
        if (!terminalizing.get()) Process.killProcess(processId)
    }

    private fun Intent.parcelableResultReceiver(key: String): ResultReceiver? {
        @Suppress("DEPRECATION")
        return getParcelableExtra(key) as? ResultReceiver
    }

    companion object {
        private const val TAG = "ByedpiValidator"
        const val ACTION_VALIDATE = "io.github.firstagentdev.byezapret.action.VALIDATE_BYEDPI"
        const val EXTRA_ARGUMENTS = "byedpi.arguments"
        const val EXTRA_CALLBACK = "byedpi.callback"
        const val EXTRA_PROCESS_ID = "byedpi.process_id"
        const val EXTRA_PROCESS_INSTANCE_ID = "byedpi.process_instance_id"
        const val EXTRA_ERROR = "byedpi.error"

        const val RESULT_ACCEPTED = 1
        const val RESULT_REJECTED = 2
        const val RESULT_INVALID_REQUEST = 3
        const val RESULT_FAILED = 4

        private val PROCESS_INSTANCE_ID = UUID.randomUUID().toString()
        private const val MAX_ARGUMENTS = 128
        private const val MAX_ARGUMENT_CHARS = 4096
    }
}
