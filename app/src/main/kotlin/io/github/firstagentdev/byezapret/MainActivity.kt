package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import java.lang.ref.WeakReference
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
    private var vpnConsentPending = false
    private var vpnStartRequested = false
    private var replaceExistingVpn = false
    private var startGeneration = 0
    private var presetValidationGeneration = 0
    private var engineStatusQueryId = 0L
    private var vpnStatusQueryId = 0L

    private val vpnCallback = VpnActivityReceiver(this, mainHandler)
    private val engineCallback = EngineActivityReceiver(this, mainHandler)

    private fun handleVpnResult(resultCode: Int, resultData: Bundle?) {
        val queryId = resultData?.takeIf { it.containsKey(VpnModeService.EXTRA_STATUS_QUERY_ID) }
            ?.getLong(VpnModeService.EXTRA_STATUS_QUERY_ID)
        if (queryId != null && queryId != vpnStatusQueryId) return
        when (resultCode) {
            VpnModeService.RESULT_READY -> {
                vpnConsentPending = false
                vpnStartRequested = true
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_running)
            }
            VpnModeService.RESULT_STARTING -> {
                vpnConsentPending = false
                vpnStartRequested = true
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_starting)
            }
            VpnModeService.RESULT_STOPPING -> {
                vpnStartRequested = true
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopping)
            }
            VpnModeService.RESULT_STOPPED -> {
                vpnConsentPending = false
                vpnStartRequested = false
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
            }
            VpnModeService.RESULT_FAILED -> {
                vpnConsentPending = false
                vpnStartRequested = false
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    resultData?.getString(VpnModeService.EXTRA_ERROR) ?: "Неизвестная ошибка",
                )
            }
        }
    }

    private fun handleEngineResult(resultCode: Int, resultData: Bundle?) {
        val queryId = resultData?.takeIf { it.containsKey(ByedpiEngineService.EXTRA_STATUS_QUERY_ID) }
            ?.getLong(ByedpiEngineService.EXTRA_STATUS_QUERY_ID)
        if (queryId != null && queryId != engineStatusQueryId) return
        when (resultCode) {
            ByedpiEngineService.RESULT_READY -> {
                validationPending = false
                engineStartRequested = true
                engineStopRequested = false
                findViewById<TextView>(R.id.proxy_status).text =
                    getString(R.string.proxy_running, ByedpiEngineClient.REVISION)
            }
            ByedpiEngineService.RESULT_STARTING -> {
                engineStartRequested = true
                engineStopRequested = false
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_starting)
            }
            ByedpiEngineService.RESULT_STOPPING -> {
                engineStartRequested = true
                engineStopRequested = true
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopping)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.start_proxy_button).setOnClickListener { startProxy() }
        findViewById<Button>(R.id.stop_proxy_button).setOnClickListener { stopProxy() }
        findViewById<Button>(R.id.start_vpn_button).setOnClickListener { requestVpnStart() }
        findViewById<Button>(R.id.stop_vpn_button).setOnClickListener { stopVpn() }
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { previewStrategy() }
        if (VpnModeService.isActive) {
            vpnStartRequested = true
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_running)
        }
    }

    private fun requestVpnStart() {
        if (vpnConsentPending || vpnStartRequested) return
        if (hasActiveVpnNetwork()) {
            AlertDialog.Builder(this)
                .setTitle(R.string.vpn_conflict_title)
                .setMessage(R.string.vpn_conflict_message)
                .setPositiveButton(R.string.vpn_conflict_replace) { _, _ -> beginVpnConsent(replace = true) }
                .setNeutralButton(R.string.vpn_conflict_proxy_only) { _, _ ->
                    findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_conflict_proxy_selected)
                    startProxy()
                }
                .setNegativeButton(R.string.vpn_conflict_cancel) { _, _ ->
                    findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
                }
                .show()
            return
        }
        beginVpnConsent(replace = false)
    }

    private fun hasActiveVpnNetwork(): Boolean {
        val connectivity = getSystemService(ConnectivityManager::class.java)
        return connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } || connectivity.activeNetwork?.let { active ->
            connectivity.getNetworkCapabilities(active)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        } == true
    }

    private fun beginVpnConsent(replace: Boolean) {
        replaceExistingVpn = replace
        vpnConsentPending = true
        findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_consent_pending)
        val consentIntent = android.net.VpnService.prepare(this)
        if (consentIntent == null) {
            vpnConsentPending = false
            startVpnService()
        } else {
            startActivityForResult(consentIntent, VPN_CONSENT_REQUEST)
        }
    }

    @Deprecated("Android VPN consent is delivered through Activity result on this API surface")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != VPN_CONSENT_REQUEST) return
        vpnConsentPending = false
        if (resultCode == RESULT_OK) {
            startVpnService()
        } else {
            vpnStartRequested = false
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_consent_denied)
        }
    }

    private fun startVpnService() {
        vpnStatusQueryId++
        try {
            vpnStartRequested = true
            VpnModeService.start(this, vpnCallback, replaceExistingVpn)
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_starting)
        } catch (failure: RuntimeException) {
            vpnStartRequested = false
            findViewById<TextView>(R.id.vpn_status).text = getString(
                R.string.vpn_failed,
                failure.message ?: "Не удалось запросить запуск VPN",
            )
        }
    }

    private fun stopVpn() {
        vpnStatusQueryId++
        if (!vpnConsentPending && !vpnStartRequested) {
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
            return
        }
        VpnModeService.stop(this, vpnCallback)
        findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopping)
    }

    private fun startProxy() {
        if (validationPending || presetValidationPending || engineStartRequested) return
        engineStatusQueryId++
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
        engineStatusQueryId++
        startGeneration++
        validationPending = false
        if (engineStopRequested) return

        // Activity-local flags can be reset by recreation while the isolated :engine
        // service survives. Stop is idempotent in the service, including its IDLE state,
        // so always ask the service instead of treating a missing local start flag as proof
        // that the process/listener is already gone.
        engineStopRequested = true
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopping)
        runCatching { ByedpiEngineClient.stop(this, engineCallback) }
            .onFailure {
                engineStopRequested = false
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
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
                val hostlist = when (val parsed = ByedpiHostlist.parse(
                    findViewById<EditText>(R.id.hostlist_input).text.toString(),
                )) {
                    is HostlistResult.Accepted -> parsed.hostlist
                    is HostlistResult.Rejected -> {
                        errorView.text = "Hostlist отклонён: ${parsed.reason}"
                        return
                    }
                }
                val configuration = ByedpiConfiguration(preset, hostlist)
                findViewById<TextView>(R.id.strategy_preview_label).text = configuration.summary()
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
                    configuration.toNativeArgv() + ByedpiEngineClient.neutralDefaultArguments()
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
                                findViewById<TextView>(R.id.active_strategy_label).text = configuration.summary()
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

    override fun onResume() {
        super.onResume()
        if (!validationPending && !presetValidationPending) {
            val queryId = ++engineStatusQueryId
            runCatching { ByedpiEngineClient.queryStatus(this, engineCallback, queryId) }
                .onFailure {
                    findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                }
        }
        if (!vpnConsentPending) {
            val queryId = ++vpnStatusQueryId
            runCatching { VpnModeService.queryStatus(this, vpnCallback, queryId) }
                .onFailure {
                    findViewById<TextView>(R.id.vpn_status).text = getString(
                        R.string.vpn_failed,
                        it.message ?: "Не удалось получить состояние VPN",
                    )
                }
        }
    }

    override fun onDestroy() {
        startGeneration++
        presetValidationGeneration++
        presetValidationPending = false
        // Activity lifetime is not engine lifetime. Explicit Stop and service task
        // removal own shutdown; rotations, process recreation and system callbacks do not.
        validationExecutor.shutdownNow()
        super.onDestroy()
    }

    private class VpnActivityReceiver(activity: MainActivity, handler: Handler) : ResultReceiver(handler) {
        private val activity = WeakReference(activity)
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            activity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                ?.handleVpnResult(resultCode, resultData)
        }
    }

    private class EngineActivityReceiver(activity: MainActivity, handler: Handler) : ResultReceiver(handler) {
        private val activity = WeakReference(activity)
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            activity.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                ?.handleEngineResult(resultCode, resultData)
        }
    }

    private companion object {
        const val VPN_CONSENT_REQUEST = 4102
    }
}
