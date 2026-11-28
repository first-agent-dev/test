package io.github.firstagentdev.byezapret

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** App-owned typed importer -> native validation boundary; it never activates an engine. */
object ByedpiValidatorClient {
    private val requestLock = Any()

    /** Parse the user line into typed operations before lowering canonical arguments for JNI. */
    fun validateImportedLine(
        context: Context,
        sourceLine: String,
        listenerPort: Int = DEFAULT_LISTENER_PORT,
        timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    ): ValidationResult {
        if (listenerPort !in 1..65535) return ValidationResult.Rejected("Локальный порт вне допустимого диапазона")
        val preset = when (val parsed = ByedpiCliImporter.parse(sourceLine)) {
            is ImportResult.Rejected -> return ValidationResult.Rejected(parsed.message)
            is ImportResult.Accepted -> parsed.preset
        }
        val arguments = try {
            preset.toNativeArgv() + listOf("--ip", "127.0.0.1", "--port", listenerPort.toString())
        } catch (failure: IllegalArgumentException) {
            return ValidationResult.Rejected(failure.message ?: "Стратегию нельзя понизить до native argv")
        }
        return validateArguments(context, arguments, timeoutMs)
    }

    internal fun validateArguments(
        context: Context,
        arguments: List<String>,
        timeoutMs: Long,
    ): ValidationResult {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Native validation must not block the main thread"
        }
        if (arguments.isEmpty() || arguments.size > MAX_ARGUMENTS || arguments.any { it.isEmpty() || '\u0000' in it } ||
            arguments.sumOf(String::length) > MAX_ARGUMENT_CHARS
        ) {
            return ValidationResult.Failed("Native-аргументы превышают безопасные ограничения")
        }

        return synchronized(requestLock) {
            val latch = CountDownLatch(1)
            var result: ValidationResult = ValidationResult.Failed("Нет ответа от native-валидатора")
            val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    val processId = resultData?.getInt(ByedpiValidatorService.EXTRA_PROCESS_ID, -1) ?: -1
                    val error = resultData?.getString(ByedpiValidatorService.EXTRA_ERROR)
                    result = when (resultCode) {
                        ByedpiValidatorService.RESULT_ACCEPTED -> ValidationResult.Accepted(
                            processId = processId,
                            processInstanceId = resultData?.getString(ByedpiValidatorService.EXTRA_PROCESS_INSTANCE_ID).orEmpty(),
                        )
                        ByedpiValidatorService.RESULT_REJECTED,
                        ByedpiValidatorService.RESULT_INVALID_REQUEST -> ValidationResult.Rejected(
                            error ?: "ByeDPI отклонил конфигурацию",
                            processId,
                        )
                        ByedpiValidatorService.RESULT_FAILED -> ValidationResult.Failed(error ?: "Ошибка native-валидации")
                        else -> ValidationResult.Failed(error ?: "Native-валидатор вернул неизвестный статус")
                    }
                    latch.countDown()
                }
            }
            val intent = Intent(context, ByedpiValidatorService::class.java)
                .setAction(ByedpiValidatorService.ACTION_VALIDATE)
                .putExtra(ByedpiValidatorService.EXTRA_ARGUMENTS, arguments.toTypedArray())
                .putExtra(ByedpiValidatorService.EXTRA_CALLBACK, receiver)

            try {
                context.startService(intent)
            } catch (failure: RuntimeException) {
                return@synchronized ValidationResult.Failed(
                    failure.message ?: "Не удалось запустить native-валидатор",
                )
            }

            try {
                if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                    context.stopService(intent)
                    ValidationResult.Failed("Истекло время ожидания native-валидации")
                } else {
                    result
                }
            } catch (interrupted: InterruptedException) {
                context.stopService(intent)
                Thread.currentThread().interrupt()
                ValidationResult.Failed("Native-валидация отменена")
            }
        }
    }

    sealed interface ValidationResult {
        data class Accepted(val processId: Int, val processInstanceId: String) : ValidationResult
        data class Rejected(val reason: String, val processId: Int = -1) : ValidationResult
        data class Failed(val reason: String) : ValidationResult
    }

    private const val DEFAULT_LISTENER_PORT = 1080
    private const val DEFAULT_TIMEOUT_MS = 5_000L
    private const val MAX_ARGUMENTS = 128
    private const val MAX_ARGUMENT_CHARS = 4096
}
