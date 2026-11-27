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
    private var engineStartRequested = false
    private var engineStopRequested = false
    private var startGeneration = 0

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
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { previewStrategy() }
    }

    private fun startProxy() {
        if (validationPending || engineStartRequested) return
        validationPending = true
        engineStopRequested = false
        val requestGeneration = ++startGeneration
        val arguments = ByedpiEngineClient.neutralDefaultArguments()
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_starting)
        findViewById<TextView>(R.id.validation_error).text = ""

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
                        try {
                            ByedpiEngineClient.start(this, arguments, engineCallback)
                            engineStartRequested = true
                        } catch (failure: RuntimeException) {
                            engineStartRequested = false
                            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                            findViewById<TextView>(R.id.validation_error).text =
                                failure.message ?: "Не удалось запросить запуск ByeDPI"
                        }
                    }
                    is ByedpiValidatorClient.ValidationResult.Rejected -> {
                        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                        findViewById<TextView>(R.id.validation_error).text = validation.reason
                    }
                    is ByedpiValidatorClient.ValidationResult.Failed -> {
                        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                        findViewById<TextView>(R.id.validation_error).text = validation.reason
                    }
                }
            }
        }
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

    /** Parse and preview only. A profile cannot replace last-good before Q25 native validation. */
    private fun previewStrategy() {
        val input = findViewById<EditText>(R.id.strategy_json_input).text.toString()
        val errorView = findViewById<TextView>(R.id.validation_error)
        when (val result = ByedpiCliImporter.parse(input)) {
            is ImportResult.Rejected -> {
                errorView.text = getString(R.string.strategy_rejected, result.message)
            }
            is ImportResult.Accepted -> {
                findViewById<TextView>(R.id.strategy_preview_label).text = result.preset.summary()
                val notices = result.preset.warnings.toMutableList()
                if (result.preset.requiredCapabilities.isNotEmpty()) {
                    notices += getString(R.string.capability_check_pending)
                }
                notices += getString(R.string.native_validation_pending)
                errorView.text = notices.joinToString("\n")
            }
        }
    }

    override fun onDestroy() {
        startGeneration++
        if (engineStartRequested && !engineStopRequested) {
            engineStopRequested = true
            runCatching { ByedpiEngineClient.stop(this, engineCallback) }
        }
        validationExecutor.shutdownNow()
        super.onDestroy()
    }
}
