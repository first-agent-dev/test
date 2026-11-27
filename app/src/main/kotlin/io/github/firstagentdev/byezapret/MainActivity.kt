package io.github.firstagentdev.byezapret

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.util.concurrent.Executors

/** Main screen; every Proxy start is validated and owned by the isolated ByeDPI service. */
class MainActivity : Activity() {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val validationExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-start-validation").apply { isDaemon = true }
    }
    private var validationPending = false
    private var presetValidationPending = false
    private var activeArguments = ByedpiEngineClient.neutralDefaultArguments()
    private var activeArgumentsValidated = false
    private var engineStartRequested = false
    private var engineStopRequested = false
    private var startGeneration = 0
    private var presetValidationGeneration = 0

    private val engineCallback = object : ResultReceiver(mainHandler) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            when (resultCode) {
                ByedpiEngineService.RESULT_READY -> {
                    validationPending = false
                    engineStartRequested = true
                    engineStopRequested = false
                    findViewById<TextView>(R.id.proxy_status).text =
                        getString(R.string.proxy_running, ByedpiEngineClient.REVISION)
                }
                ByedpiEngineService.RESULT_STOPPED -> {
                    validationPending = false
                    engineStartRequested = false
                    engineStopRequested = false
                    findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopped)
                }
                ByedpiEngineService.RESULT_FAILED -> {
                    validationPending = false
                    engineStartRequested = false
                    engineStopRequested = false
                    findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                    resultData?.getString(ByedpiEngineService.EXTRA_ERROR)?.let { reason ->
                        findViewById<TextView>(R.id.validation_error).text = reason
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.start_proxy_button).setOnClickListener { startProxy() }
        findViewById<Button>(R.id.stop_proxy_button).setOnClickListener { stopProxy() }
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { /* MUTATION WITNESS: bypass the real import caller. */ }
    }

    private fun startProxy() {
        if (validationPending || presetValidationPending || engineStartRequested) return
        validationPending = true
        engineStopRequested = false
        val requestGeneration = ++startGeneration
        val arguments = activeArguments.toList()
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_starting)
        findViewById<TextView>(R.id.validation_error).text = ""

        if (activeArgumentsValidated) {
            validationPending = false
            launchEngine(arguments)
            return
        }

        validationExecutor.execute {
            val validation = ByedpiValidatorClient.validateArguments(
                applicationContext,
                arguments,
                timeoutMs = 8_000,
            )
            mainHandler.post {
                if (requestGeneration != startGeneration || isFinishing || isDestroyed) return@post
                validationPending = false
                when (validation) {
                    is ByedpiValidatorClient.ValidationResult.Accepted -> {
                        activeArgumentsValidated = true
                        launchEngine(arguments)
                    }
                    is ByedpiValidatorClient.ValidationResult.Rejected -> showStartFailure(validation.reason)
                    is ByedpiValidatorClient.ValidationResult.Failed -> showStartFailure(validation.reason)
                }
            }
        }
    }

    private fun launchEngine(arguments: List<String>) {
        try {
            ByedpiEngineClient.start(this, arguments, engineCallback)
            engineStartRequested = true
        } catch (failure: RuntimeException) {
            engineStartRequested = false
            showStartFailure(failure.message ?: "Не удалось запросить запуск ByeDPI")
        }
    }

    private fun showStartFailure(reason: String) {
        engineStartRequested = false
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
        findViewById<TextView>(R.id.validation_error).text = reason
    }

    private fun stopProxy() {
        startGeneration++
        validationPending = false
        if (engineStartRequested && !engineStopRequested) {
            engineStopRequested = true
            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopping)
            runCatching { ByedpiEngineClient.stop(this, engineCallback) }
                .onFailure {
                    findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                }
        } else if (!engineStartRequested) {
            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopped)
        }
    }

    /** Import is a typed preview; only the disposable native parser may promote it to last-good. */
    private fun previewStrategy() {
        val generation = ++presetValidationGeneration
        presetValidationPending = false
        val input = findViewById<EditText>(R.id.strategy_json_input).text.toString()
        val errorView = findViewById<TextView>(R.id.validation_error)
        when (val result = ByedpiCliImporter.parse(input)) {
            is ImportResult.Rejected -> {
                errorView.text = getString(R.string.strategy_rejected, result.message)
            }
            is ImportResult.Accepted -> {
                val preset = result.preset
                findViewById<TextView>(R.id.strategy_preview_label).text = preset.summary()
                val notices = preset.warnings.toMutableList()
                if (preset.requiredCapabilities.isNotEmpty()) {
                    notices += getString(R.string.capability_check_pending)
                }
                notices += getString(R.string.native_validation_pending)
                errorView.text = notices.joinToString("\n")
                if (preset.requiredCapabilities.isNotEmpty()) {
                    return
                }
                val arguments = try {
                    preset.toNativeArgv() + ByedpiEngineClient.neutralDefaultArguments()
                } catch (failure: IllegalArgumentException) {
                    errorView.text = getString(
                        R.string.strategy_rejected,
                        failure.message ?: "Стратегию нельзя понизить до native argv",
                    )
                    return
                }
                presetValidationPending = true

                validationExecutor.execute {
                    val validation = ByedpiValidatorClient.validateArguments(
                        applicationContext,
                        arguments,
                        timeoutMs = 8_000,
                    )
                    mainHandler.post {
                        if (generation != presetValidationGeneration || isFinishing || isDestroyed) return@post
                        presetValidationPending = false
                        when (validation) {
                            is ByedpiValidatorClient.ValidationResult.Accepted -> {
                                activeArguments = arguments
                                activeArgumentsValidated = true
                                findViewById<TextView>(R.id.active_strategy_label).text = preset.summary()
                                notices.remove(getString(R.string.native_validation_pending))
                                notices += getString(R.string.native_validation_accepted)
                                errorView.text = notices.joinToString("\n")
                            }
                            is ByedpiValidatorClient.ValidationResult.Rejected -> {
                                errorView.text = getString(R.string.strategy_rejected, validation.reason)
                            }
                            is ByedpiValidatorClient.ValidationResult.Failed -> {
                                errorView.text = validation.reason
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        startGeneration++
        presetValidationGeneration++
        presetValidationPending = false
        if (engineStartRequested && !engineStopRequested) {
            engineStopRequested = true
            runCatching { ByedpiEngineClient.stop(this, engineCallback) }
        }
        validationExecutor.shutdownNow()
        super.onDestroy()
    }
}
