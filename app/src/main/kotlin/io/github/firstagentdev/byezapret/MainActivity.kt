package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.util.Log
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import org.json.JSONArray

/** Main screen; every Proxy start is validated and owned by the isolated ByeDPI service. */
class MainActivity : Activity() {
    private val controller: DpiController = DpiControllerHolder.controller
    private val controllerListener: (DpiUiState) -> Unit = { state -> renderControllerState(state) }
    private val tgController: TgController = TgControllerHolder.controller
    private val tgControllerListener: (TgUiState) -> Unit = { state -> renderTgState(state) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val validationExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-start-validation").apply { isDaemon = true }
    }
    private var validationPending = false
    private var presetValidationPending = false
    private var activeArguments = ByedpiEngineClient.neutralDefaultArguments()
    private var runtimeArguments: List<String> = emptyList()
    private var activePreset: ByeDpiPreset? = null
    private lateinit var domainSetStore: DomainSetStore
    private var domainSetDraftGroups: List<DomainGroup> = emptyList()
    private var domainSetPrevious: DomainSetSelection? = null
    private var activeArgumentsValidated = false
    private var renderedStrategyLine = ""
    private var renderedHostlistText = ""
    private val previewInvalidatingWatcher = object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(text: Editable?) {
            val strategyStale = findViewById<EditText>(R.id.strategy_json_input).text.toString() != renderedStrategyLine
            val hostlistStale = findViewById<EditText>(R.id.hostlist_input).text.toString() != renderedHostlistText
            if (strategyStale || hostlistStale) {
                findViewById<TextView>(R.id.strategy_preview_label).setText(R.string.strategy_preview_empty)
                findViewById<TextView>(R.id.validation_error).text = ""
            }
        }
    }
    private var engineStartRequested = false
    private var engineStopRequested = false
    private var engineTerminalObserved = false
    private var engineRunId = 0L
    private var vpnConsentPending = false
    private var vpnStartRequested = false
    private var vpnStopRequested = false
    private var vpnTerminalObserved = false
    private var vpnRunId = 0L
    private var replaceExistingVpn = false
    private var startGeneration = 0
    private var presetValidationGeneration = 0
    private var engineStatusQueryId = 0L
    private var engineStatusKnown = false
    private var engineExitWaitGeneration = 0
    private var vpnStatusQueryId = 0L
    private var candidatePhase = CandidatePhase.IDLE
    private var candidateArguments: List<String> = emptyList()
    private var recoveryArguments: List<String> = emptyList()
    private var recoveryWasRunning = false
    private var candidateReport = ""
    private var candidateTimer: Runnable? = null
    private var recoveryTargetTimer: Runnable? = null

    private val vpnCallback = VpnActivityReceiver(this, mainHandler)
    private val engineCallback = EngineActivityReceiver(this, mainHandler)
    // Keep the API-33 callback out of this Activity's field signature on API-29+ devices.
    private var backInvokedCallback: Any? = null

    private fun handleVpnResult(resultCode: Int, resultData: Bundle?) {
        val queryId = resultData?.takeIf { it.containsKey(VpnModeService.EXTRA_STATUS_QUERY_ID) }
            ?.getLong(VpnModeService.EXTRA_STATUS_QUERY_ID)
        if (queryId != null && queryId != vpnStatusQueryId) return
        val resultRunId = resultData?.getLong(VpnModeService.EXTRA_RUN_ID, 0L) ?: 0L
        val callbackPhase = when (resultCode) {
            VpnModeService.RESULT_READY -> VpnLifecyclePhase.READY
            VpnModeService.RESULT_STARTING -> VpnLifecyclePhase.STARTING
            VpnModeService.RESULT_STOPPING -> VpnLifecyclePhase.STOPPING
            VpnModeService.RESULT_STOPPED -> VpnLifecyclePhase.STOPPED
            VpnModeService.RESULT_FAILED -> VpnLifecyclePhase.TERMINAL
            else -> return
        }
        if (!shouldApplyVpnCallback(vpnRunId, vpnTerminalObserved, vpnStopRequested, resultRunId, callbackPhase)) return
        if (resultRunId > vpnRunId) {
            vpnRunId = resultRunId
            vpnTerminalObserved = false
            vpnStopRequested = false
        }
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
                vpnStopRequested = true
                vpnStartRequested = true
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopping)
            }
            VpnModeService.RESULT_STOPPED -> {
                vpnTerminalObserved = true
                vpnStopRequested = false
                vpnConsentPending = false
                vpnStartRequested = false
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
            }
            VpnModeService.RESULT_FAILED -> {
                vpnTerminalObserved = true
                vpnStopRequested = false
                vpnConsentPending = false
                vpnStartRequested = false
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    resultData?.getString(VpnModeService.EXTRA_ERROR) ?: "Неизвестная ошибка",
                )
            }
        }
        if (isProxyStopCascadePending()) {
            val signal = when (resultCode) {
                VpnModeService.RESULT_READY -> VpnCascadeSignal.READY
                VpnModeService.RESULT_STARTING -> VpnCascadeSignal.STARTING
                VpnModeService.RESULT_STOPPING -> VpnCascadeSignal.STOPPING
                VpnModeService.RESULT_STOPPED -> VpnCascadeSignal.STOPPED
                VpnModeService.RESULT_FAILED -> VpnCascadeSignal.FAILED
                else -> null
            }
            when (signal?.let(::proxyCascadeAction)) {
                ProxyCascadeAction.REQUEST_VPN_STOP -> requestVpnStopForProxyCascade()
                ProxyCascadeAction.WAIT_FOR_VPN -> Unit // Keep cascade and runtime markers until terminal callback.
                ProxyCascadeAction.STOP_PROXY -> stopProxyEngineAfterVpnTerminal()
                null -> Unit
            }
        }
    }

    private fun handleEngineResult(resultCode: Int, resultData: Bundle?) {
        val queryId = resultData?.takeIf { it.containsKey(ByedpiEngineService.EXTRA_STATUS_QUERY_ID) }
            ?.getLong(ByedpiEngineService.EXTRA_STATUS_QUERY_ID)
        if (queryId != null && queryId != engineStatusQueryId) return
        val resultRunId = resultData?.getLong(ByedpiEngineService.EXTRA_RUN_ID, 0L) ?: 0L
        val callbackState = when (resultCode) {
            ByedpiEngineService.RESULT_STARTING -> EngineLifecycleState.STARTING
            ByedpiEngineService.RESULT_READY -> EngineLifecycleState.READY
            ByedpiEngineService.RESULT_STOPPING -> EngineLifecycleState.STOPPING
            ByedpiEngineService.RESULT_FAILED, ByedpiEngineService.RESULT_STOPPED -> EngineLifecycleState.TERMINAL
            else -> EngineLifecycleState.IDLE
        }
        if (!shouldApplyEngineCallback(engineRunId, engineTerminalObserved, engineStopRequested, resultRunId, callbackState)) return
        if (resultRunId > engineRunId) {
            engineRunId = resultRunId
            engineTerminalObserved = false
            engineStopRequested = false
        }
        engineStatusKnown = true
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
                engineTerminalObserved = true
                validationPending = false
                engineStartRequested = false
                engineStopRequested = false
                clearRuntimeArguments()
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopped)
            }
            ByedpiEngineService.RESULT_FAILED -> {
                engineTerminalObserved = true
                validationPending = false
                engineStartRequested = false
                engineStopRequested = false
                clearRuntimeArguments()
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                resultData?.getString(ByedpiEngineService.EXTRA_ERROR)?.let { reason ->
                    findViewById<TextView>(R.id.validation_error).text = reason
                }
            }
        }
        if (isProxyStopCascadePending() && isProxyStopCascadeEnginePhase() &&
            (resultCode == ByedpiEngineService.RESULT_STOPPED || resultCode == ByedpiEngineService.RESULT_FAILED)
        ) {
            clearProxyStopCascade()
        }
        if (queryId == null) handleCandidateEngineResult(resultCode)
        refreshCandidateActionEnabled()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setTitle(R.string.app_name)
        setContentView(R.layout.activity_main)
        registerBackNavigation()

        findViewById<Button>(R.id.start_proxy_button).setOnClickListener { startProxy() }
        findViewById<Button>(R.id.stop_proxy_button).setOnClickListener { stopProxy() }
        findViewById<Button>(R.id.start_vpn_button).setOnClickListener { requestVpnStart() }
        findViewById<Button>(R.id.stop_vpn_button).setOnClickListener { stopVpn() }
        findViewById<Button>(R.id.start_tg_button).setOnClickListener { startTgRelay() }
        findViewById<Button>(R.id.stop_tg_button).setOnClickListener { stopTgRelay() }
        findViewById<Button>(R.id.connect_telegram_button).setOnClickListener { connectTelegram() }
        findViewById<Button>(R.id.save_tg_settings_button).setOnClickListener { saveTgSettings() }
        findViewById<Button>(R.id.import_strategy_button).setOnClickListener { previewStrategy() }
        findViewById<Button>(R.id.open_bye_dpi_settings_button).setOnClickListener { showSettings() }
        findViewById<Button>(R.id.back_from_settings_button).setOnClickListener { showHome() }
        findViewById<Button>(R.id.domain_set_open_button).setOnClickListener { showDomainSet() }
        findViewById<Button>(R.id.back_from_domain_set_button).setOnClickListener { showHome() }
        findViewById<Button>(R.id.domain_set_save_button).setOnClickListener { saveDomainSet() }
        findViewById<EditText>(R.id.domain_set_custom_input).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) = updateDomainSetPreview()
        })
        findViewById<EditText>(R.id.strategy_json_input).addTextChangedListener(previewInvalidatingWatcher)
        findViewById<EditText>(R.id.hostlist_input).addTextChangedListener(previewInvalidatingWatcher)
        findViewById<Button>(R.id.test_candidate_button).setOnClickListener { beginCandidateTest() }
        findViewById<Button>(R.id.report_candidate_success_button).setOnClickListener {
            reportCandidate("Пользователь сообщил: настройка сработала")
        }
        findViewById<Button>(R.id.report_candidate_no_success_button).setOnClickListener {
            reportCandidate("Пользователь сообщил: результата нет")
        }
        findViewById<Button>(R.id.cancel_candidate_button).setOnClickListener { cancelCandidateTest() }
        findViewById<Button>(R.id.retry_recovery_button).setOnClickListener { retryRecovery() }
        domainSetStore = DomainSetStore(FileDomainSetPersistence(java.io.File(filesDir, "domain-sets.json")))
        loadLastGoodConfiguration()
        loadTimingSettings()
        refreshCandidateActionEnabled()
        controller.attachListener(controllerListener)
        tgController.attachListener(tgControllerListener)
        val initialTgConfig = loadOrCreateTgConfig()
        bindTgSettingsInputs(initialTgConfig)
        tgController.syncWithServiceActive(TgRelayService.isActive, initialTgConfig.port)
        ensureNotificationPermission()
        if (VpnModeService.isActive) {
            vpnStartRequested = true
            controller.onVpnStatusUpdate(VpnUiPhase.RUNNING)
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_running)
        }
        recoverInterruptedCandidateIfNeeded()
    }

    private fun renderControllerState(state: DpiUiState) {
        if (state.activeStrategyLabel.isNotBlank()) {
            findViewById<TextView>(R.id.active_strategy_label).text = state.activeStrategyLabel
        }
    }

    private val tgCallback = object : ResultReceiver(mainHandler) {
        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
            val port = resultData?.getInt(TgRelayService.EXTRA_PORT, TgRelayConfig.DEFAULT_PORT)
                ?: TgRelayConfig.DEFAULT_PORT
            val gen = resultData?.getInt(TgRelayService.EXTRA_GENERATION, 0) ?: 0
            when (resultCode) {
                TgRelayService.RESULT_READY -> tgController.onServiceState(TgUiPhase.RUNNING, port, callbackGeneration = gen)
                TgRelayService.RESULT_STOPPED -> tgController.onServiceState(TgUiPhase.STOPPED, port, callbackGeneration = gen)
                TgRelayService.RESULT_FAILED -> tgController.onServiceState(
                    TgUiPhase.FAILED,
                    port,
                    error = resultData?.getString(TgRelayService.EXTRA_ERROR) ?: "Неизвестная ошибка",
                    callbackGeneration = gen,
                )
            }
        }
    }

    private fun renderTgState(state: TgUiState) {
        val statusView = findViewById<TextView>(R.id.tg_status)
        val base = when (state.phase) {
            TgUiPhase.STOPPED -> getString(R.string.tg_stopped)
            TgUiPhase.STARTING -> getString(R.string.tg_starting)
            TgUiPhase.RUNNING -> getString(R.string.tg_running, state.port)
            TgUiPhase.STOPPING -> getString(R.string.tg_stopping)
            TgUiPhase.FAILED -> getString(R.string.tg_failed, state.error ?: "Неизвестная ошибка")
        }
        statusView.text = if (state.handoffNotice.isBlank()) base else "$base\n${state.handoffNotice}"
    }

    private fun loadOrCreateTgConfig(): TgRelayConfig {
        val prefs = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
        val decoded = TgRelayConfigCodec.decode(prefs.getString(KEY_TG_CONFIG_JSON, null))
        if (decoded is TgConfigValidation.Accepted) return decoded.config
        val fresh = (TgRelayConfigCodec.validate(
            port = TgRelayConfig.DEFAULT_PORT,
            secretHex = TgRelayConfigCodec.generateSecretHex(),
        ) as TgConfigValidation.Accepted).config
        prefs.edit().putString(KEY_TG_CONFIG_JSON, TgRelayConfigCodec.encode(fresh)).apply()
        return fresh
    }

    private fun startTgRelay() {
        val config = loadOrCreateTgConfig()
        val gen = tgController.beginStart(config.port)
        TgRelayService.start(this, config, tgCallback, gen)
    }

    private fun stopTgRelay() {
        val gen = tgController.beginStop()
        TgRelayService.stop(this, tgCallback, gen)
    }

    private fun connectTelegram() {
        val config = loadOrCreateTgConfig()
        if (!TgRelayService.isActive && tgController.state.phase != TgUiPhase.STARTING) {
            val gen = tgController.beginStart(config.port)
            TgRelayService.start(this, config, tgCallback, gen)
        }
        val uri = Uri.parse(config.toTelegramProxyUri())
        val viewIntent = Intent(Intent.ACTION_VIEW, uri)
        if (viewIntent.resolveActivity(packageManager) != null) {
            startActivity(viewIntent)
            tgController.onHandoffNotice(getString(R.string.tg_handoff_opened))
        } else {
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Telegram Proxy", config.toTelegramProxyUri()))
            tgController.onHandoffNotice(getString(R.string.tg_handoff_copied))
        }
    }

    private fun bindTgSettingsInputs(config: TgRelayConfig) {
        findViewById<EditText>(R.id.tg_cf_domains_input).setText(config.cfDomains.joinToString("\n"))
        findViewById<android.widget.CheckBox>(R.id.tg_h2_media_checkbox).isChecked = config.h2MediaEnabled
    }

    private fun saveTgSettings() {
        val current = loadOrCreateTgConfig()
        val rawDomains = findViewById<EditText>(R.id.tg_cf_domains_input).text?.toString().orEmpty()
        val decodedDomains = TgRelayConfigCodec.decodeUpstreamDomains(rawDomains)
        val h2Enabled = findViewById<android.widget.CheckBox>(R.id.tg_h2_media_checkbox).isChecked
        val validated = TgRelayConfigCodec.validate(
            port = current.port,
            secretHex = current.secretHex,
            fakeTlsDomain = current.fakeTlsDomain,
            h2MediaEnabled = h2Enabled,
            cfDomains = decodedDomains,
        )
        when (validated) {
            is TgConfigValidation.Rejected -> {
                tgController.onHandoffNotice(validated.reason)
            }
            is TgConfigValidation.Accepted -> {
                val updated = validated.config
                getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_TG_CONFIG_JSON, TgRelayConfigCodec.encode(updated))
                    .apply()
                bindTgSettingsInputs(updated)
                tgController.onHandoffNotice(getString(R.string.tg_settings_saved, updated.cfDomains.size))
                if (TgRelayService.isActive) {
                    val stopGen = tgController.beginStop()
                    TgRelayService.stop(this, tgCallback, stopGen)
                    val startGen = tgController.beginStart(updated.port)
                    TgRelayService.start(this, updated, tgCallback, startGen)
                }
            }
        }
    }

    private fun ensureNotificationPermission() {
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1443)
        }
    }

    private fun showSettings() {
        findViewById<View>(R.id.home_panel).visibility = View.GONE
        findViewById<View>(R.id.byedpi_settings_panel).visibility = View.VISIBLE
    }

    private fun showHome() {
        if (candidatePhase != CandidatePhase.IDLE) return
        findViewById<View>(R.id.byedpi_settings_panel).visibility = View.GONE
        findViewById<View>(R.id.domain_set_panel).visibility = View.GONE
        findViewById<View>(R.id.home_panel).visibility = View.VISIBLE
    }

    private fun registerBackNavigation() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val callback = OnBackInvokedCallback { navigateBack() }
        onBackInvokedDispatcher.registerOnBackInvokedCallback(
            OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            callback,
        )
        backInvokedCallback = callback
    }

    private fun navigateBack() {
        val domainSetOpen = findViewById<View>(R.id.domain_set_panel).visibility == View.VISIBLE
        val settingsOpen = findViewById<View>(R.id.byedpi_settings_panel).visibility == View.VISIBLE
        if (domainSetOpen || settingsOpen) {
            showHome()
        } else {
            finish()
        }
    }

    @Deprecated("Use OnBackInvokedCallback on API 33 and newer")
    override fun onBackPressed() {
        navigateBack()
    }

    private fun showDomainSet() {
        findViewById<View>(R.id.home_panel).visibility = View.GONE
        findViewById<View>(R.id.byedpi_settings_panel).visibility = View.GONE
        findViewById<View>(R.id.domain_set_panel).visibility = View.VISIBLE
        renderDomainSet()
    }

    private fun renderDomainSet() {
        val stored = when (val read = domainSetStore.load()) {
            is DomainSetRead.Valid -> read.selection
            DomainSetRead.Corrupt -> {
                findViewById<TextView>(R.id.domain_set_status).text =
                    "Сохранённый список доменов повреждён — используются группы по умолчанию"
                DomainSetStore.selectionOf(DomainSetDefaults.groups())
            }
            DomainSetRead.Absent -> DomainSetStore.selectionOf(DomainSetDefaults.groups())
        }
        domainSetPrevious = stored
        domainSetDraftGroups = stored.groups
        val container = findViewById<LinearLayout>(R.id.domain_set_groups_container)
        container.removeAllViews()
        stored.groups.forEach { group ->
            val checkbox = CheckBox(this).apply {
                text = group.name
                isChecked = group.enabled
                setOnCheckedChangeListener { _, checked ->
                    domainSetDraftGroups = domainSetDraftGroups.map { current ->
                        if (current.id == group.id) current.copy(enabled = checked) else current
                    }
                    updateDomainSetPreview()
                }
            }
            container.addView(checkbox)
        }
        findViewById<EditText>(R.id.domain_set_custom_input).setText(stored.customDomains.joinToString("\n"))
        updateDomainSetPreview()
    }

    private fun collectDomainSetDraft(): DomainSetSelection {
        val custom = findViewById<EditText>(R.id.domain_set_custom_input).text.toString()
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        return DomainSetStore.selectionOf(domainSetDraftGroups, custom)
    }

    private fun updateDomainSetPreview() {
        if (!::domainSetStore.isInitialized) return
        val draft = collectDomainSetDraft()
        val preview = findViewById<TextView>(R.id.domain_set_preview)
        val warning = findViewById<TextView>(R.id.domain_set_warning)
        when (val compiled = domainSetStore.compile(draft)) {
            is CompileResult.Rejected -> {
                preview.text = compiled.errors.joinToString("\n") { it.message }
                warning.visibility = View.GONE
            }
            is CompileResult.Compiled -> {
                val diff = domainSetStore.computeDiff(domainSetPrevious ?: draft, draft.customDomains)
                val parts = buildList {
                    if (diff.added.isNotEmpty()) add("Добавлено: ${diff.added.joinToString(", ")}")
                    if (diff.removed.isNotEmpty()) add("Убрано: ${diff.removed.joinToString(", ")}")
                    if (diff.invalid.isNotEmpty()) {
                        add("Неверно: ${diff.invalid.joinToString(", ") { entry -> entry.entry }}")
                    }
                    add("Итого доменов: ${compiled.scope.effectiveDomains.size}")
                }
                preview.text = parts.joinToString("\n")
                warning.visibility =
                    if (compiled.scope.isEmptySelection) View.VISIBLE else View.GONE
            }
        }
    }

    private fun saveDomainSet() {
        val draft = collectDomainSetDraft()
        val errors = domainSetStore.validate(draft)
        if (errors.isNotEmpty()) {
            findViewById<TextView>(R.id.domain_set_preview).text = errors.joinToString("\n") { it.message }
            findViewById<TextView>(R.id.domain_set_status).text = "Не сохранено: исправьте отметки и домены"
            return
        }
        val preset = activePreset
        if (preset == null) {
            findViewById<TextView>(R.id.domain_set_status).text =
                "Сначала импортируйте стратегию ByeDPI в настройках"
            return
        }
        val (arguments, configuration) = when (val composed = domainSetStore.compose(draft, preset)) {
            is ComposeResult.Rejected -> {
                findViewById<TextView>(R.id.domain_set_status).text =
                    "Не сохранено: ${composed.error.message}"
                return
            }
            is ComposeResult.Composed ->
                composed.argv + ByedpiEngineClient.neutralDefaultArguments() to composed.configuration
        }
        val status = findViewById<TextView>(R.id.domain_set_status)
        status.text = "Проверка доменов движком…"
        presetValidationPending = true
        val generation = ++presetValidationGeneration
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
                        if (domainSetStore.save(draft) !is DomainSetSaveResult.Saved) {
                            status.text = "Не удалось сохранить список доменов"
                            return@post
                        }
                        val hostlist = configuration.hostlist
                        activeArguments = arguments
                        activeArgumentsValidated = true
                        activePreset = preset
                        val activeLabel = configuration.summary()
                        if (!persistSessionState(SessionState(preset.sourceLine, hostlist.domains))) {
                            status.text = "Не удалось сохранить конфигурацию ByeDPI"
                            return@post
                        }
                        renderSessionState(preset.sourceLine, hostlist.domains.joinToString("\n"), activeLabel)
                        updateDomainSetPreview()
                        status.text = if (hostlist.domains.isEmpty()) {
                            "Домены обновлены. Обрабатывается весь трафик"
                        } else {
                            "Домены обновлены: ${hostlist.domains.size}"
                        }
                    }
                    is ByedpiValidatorClient.ValidationResult.Rejected -> {
                        status.text = "Домены отклонены движком: ${validation.reason}"
                    }
                    is ByedpiValidatorClient.ValidationResult.Failed -> {
                        status.text = validation.reason
                    }
                }
            }
        }
    }

    private fun loadLastGoodConfiguration() {
        val preferences = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
        runtimeArguments = decodeArguments(preferences.getString(KEY_RUNTIME_ARGUMENTS_JSON, null))
        val hasLegacy = preferences.contains(KEY_LAST_GOOD_ARGV_JSON) || preferences.contains(KEY_LAST_GOOD_ARGUMENTS)
        val session = when (
            val decoded = SessionStateStore.decode(preferences.getString(KEY_SESSION_STATE_JSON, null))
        ) {
            is SessionLoadResult.Valid -> decoded.state
            is SessionLoadResult.Corrupt -> {
                invalidateLoadedSession(decoded.reason)
                return
            }
            SessionLoadResult.Absent -> when (
                val legacy = PresetStore.decode(
                    rawJson = preferences.getString(KEY_LAST_GOOD_PRESET_JSON, null),
                    expectedEngineRevision = ByedpiEngineClient.REVISION,
                    hasLegacyUnversionedData = hasLegacy,
                )
            ) {
                is PresetLoadResult.Valid -> SessionStateStore.deriveFromLegacy(legacy.preset) ?: run {
                    invalidateLoadedSession("В last-good нет строки стратегии — импортируйте стратегию заново")
                    return
                }
                is PresetLoadResult.Invalidated -> {
                    invalidateLoadedSession(legacy.reason)
                    return
                }
                PresetLoadResult.Empty -> {
                    activePreset = null
                    return
                }
            }
        }
        when (val materialized = SessionStateStore.materialize(session, ByedpiEngineClient.neutralDefaultArguments())) {
            is SessionMaterializeResult.Invalid -> invalidateLoadedSession(materialized.reason)
            is SessionMaterializeResult.Materialized -> {
                activeArguments = materialized.argv
                activeArgumentsValidated = true
                controller.onPresetLoaded(
                    label = materialized.label,
                    arguments = materialized.argv,
                    validated = true,
                )
                activePreset = materialized.preset
                renderSessionState(
                    strategyLine = materialized.state.strategyLine,
                    hostlistText = materialized.state.hostlistDomains.joinToString("\n"),
                    label = materialized.label,
                )
            }
        }
    }

    /** Single render seam: a committed session state reaches the UI only through here. */
    private fun renderSessionState(strategyLine: String, hostlistText: String, label: String) {
        renderedStrategyLine = strategyLine
        renderedHostlistText = hostlistText
        findViewById<EditText>(R.id.strategy_json_input).setText(strategyLine)
        findViewById<EditText>(R.id.hostlist_input).setText(hostlistText)
        findViewById<TextView>(R.id.strategy_preview_label).text = label
        findViewById<TextView>(R.id.active_strategy_label).text = label
    }

    private fun invalidateLoadedSession(reason: String) {
        activeArguments = ByedpiEngineClient.neutralDefaultArguments()
        activeArgumentsValidated = false
        controller.onPresetLoaded(
            label = getString(R.string.active_strategy_default),
            arguments = activeArguments,
            validated = false,
            warning = reason,
        )
        findViewById<TextView>(R.id.active_strategy_label).setText(R.string.active_strategy_default)
        findViewById<TextView>(R.id.validation_error).text = reason
        activePreset = null
    }

    private fun loadTimingSettings() {
        val preferences = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
        findViewById<EditText>(R.id.candidate_window_seconds).setText(
            (preferences.getLong(KEY_CANDIDATE_TARGET_MS, DEFAULT_CANDIDATE_TARGET_MS) / 1_000L).toString(),
        )
        findViewById<EditText>(R.id.recovery_target_seconds).setText(
            (preferences.getLong(KEY_RECOVERY_TARGET_MS, DEFAULT_RECOVERY_TARGET_MS) / 1_000L).toString(),
        )
    }

    private fun beginCandidateTest() {
        if (candidatePhase != CandidatePhase.IDLE || validationPending || presetValidationPending || engineStopRequested) return
        if (!engineStatusKnown) {
            showCandidateStatus("Нельзя начать тест: ожидается достоверное состояние Proxy")
            return
        }
        val configuration = when (val parsed = ByedpiCliImporter.parse(
            findViewById<EditText>(R.id.strategy_json_input).text.toString(),
        )) {
            is ImportResult.Accepted -> parsed.preset
            is ImportResult.Rejected -> {
                showCandidateStatus("Кандидат не запущен: ${parsed.message}")
                return
            }
        }
        val hostlist = when (val parsed = ByedpiHostlist.parse(
            findViewById<EditText>(R.id.hostlist_input).text.toString(),
        )) {
            is HostlistResult.Accepted -> parsed.hostlist
            is HostlistResult.Rejected -> {
                showCandidateStatus("Кандидат не запущен: hostlist отклонён: ${parsed.reason}")
                return
            }
        }
        if (configuration.requiredCapabilities.isNotEmpty()) {
            showCandidateStatus("Кандидат не запущен: возможности устройства не проверены")
            return
        }
        val arguments = try {
            ByedpiConfiguration(configuration, hostlist).toNativeArgv() + ByedpiEngineClient.neutralDefaultArguments()
        } catch (failure: IllegalArgumentException) {
            showCandidateStatus("Кандидат не запущен: ${failure.message ?: "неверная стратегия"}")
            return
        }
        candidatePhase = CandidatePhase.VALIDATING
        showCandidateReport("")
        setCandidateControlsLocked(true)
        showCandidateStatus("Проверка кандидата: безопасная проверка стратегии")
        val generation = ++candidateGeneration
        validationExecutor.execute {
            val result = ByedpiValidatorClient.validateArguments(applicationContext, arguments, timeoutMs = 8_000)
            mainHandler.post {
                if (generation != candidateGeneration || isFinishing || isDestroyed) return@post
                when (result) {
                    is ByedpiValidatorClient.ValidationResult.Accepted -> prepareCandidate(arguments)
                    is ByedpiValidatorClient.ValidationResult.Rejected -> candidateValidationFailed(result.reason)
                    is ByedpiValidatorClient.ValidationResult.Failed -> candidateValidationFailed(result.reason)
                }
            }
        }
    }

    private var candidateGeneration = 0

    private fun candidateValidationFailed(reason: String) {
        candidatePhase = CandidatePhase.IDLE
        setCandidateControlsLocked(false)
        showCandidateStatus("Кандидат не запущен: $reason")
    }

    private fun prepareCandidate(arguments: List<String>) {
        candidateArguments = arguments
        recoveryWasRunning = engineStartRequested
        if (recoveryWasRunning && runtimeArguments.isEmpty()) {
            candidatePhase = CandidatePhase.IDLE
            setCandidateControlsLocked(false)
            showCandidateStatus("Кандидат не запущен: невозможно подтвердить аргументы текущего Proxy")
            return
        }
        recoveryArguments = if (recoveryWasRunning) runtimeArguments.toList() else activeArguments.toList()
        candidateWindowMillis()
        recoveryTargetMillis()
        candidateReport = ""
        if (!persistCandidateJournal("candidate_active")) {
            candidatePhase = CandidatePhase.IDLE
            setCandidateControlsLocked(false)
            showCandidateStatus("Кандидат не запущен: не удалось безопасно сохранить состояние для восстановления")
            return
        }
        candidatePhase = CandidatePhase.STOPPING_BASELINE
        setCandidateControlsLocked(true)
        showCandidateStatus("Подготовка временного кандидата")
        if (recoveryWasRunning) {
            engineStatusQueryId++
            engineStopRequested = true
            runCatching { ByedpiEngineClient.stop(this, engineCallback) }
                .onFailure { failCandidateStart(it.message ?: "Не удалось остановить текущую конфигурацию") }
        } else {
            startCandidateEngine()
        }
    }

    private fun startCandidateEngine() {
        waitForEngineProcessExit(
            onExited = {
                candidatePhase = CandidatePhase.STARTING
                if (isTestFault(FAULT_CANDIDATE_START)) {
                    failCandidateStart("отказ тестового запуска")
                    return@waitForEngineProcessExit
                }
                showCandidateStatus("Запуск временного кандидата")
                if (!persistRuntimeArguments(candidateArguments)) {
                    failCandidateStart("не удалось сохранить аргументы временного запуска")
                    return@waitForEngineProcessExit
                }
                engineStatusQueryId++
                runCatching { ByedpiEngineClient.start(this, candidateArguments, engineCallback) }
                    .onFailure {
                        clearRuntimeArguments()
                        failCandidateStart(it.message ?: "Не удалось запустить кандидата")
                    }
            },
            onTimeout = { failCandidateStart("изолированный процесс ByeDPI не завершился после Stop") },
        )
    }

    private fun waitForEngineProcessExit(onExited: () -> Unit, onTimeout: () -> Unit) {
        val generation = ++engineExitWaitGeneration
        var attempts = 0
        lateinit var poll: Runnable
        poll = Runnable {
            if (generation != engineExitWaitGeneration || isFinishing || isDestroyed) return@Runnable
            if (!isEngineProcessRunning()) {
                engineExitWaitGeneration++
                onExited()
            } else if (attempts >= ENGINE_EXIT_WAIT_ATTEMPTS) {
                engineExitWaitGeneration++
                onTimeout()
            } else {
                attempts++
                mainHandler.postDelayed(poll, ENGINE_EXIT_POLL_INTERVAL_MS)
            }
        }
        poll.run()
    }

    private fun isEngineProcessRunning(): Boolean {
        val manager = getSystemService(ActivityManager::class.java)
        return manager.runningAppProcesses?.any { it.processName == "$packageName:engine" } == true
    }

    private fun handleCandidateEngineResult(resultCode: Int) {
        when (candidateEngineResultAction(candidatePhase, resultCode)) {
            CandidateResultAction.START_CANDIDATE_ENGINE -> startCandidateEngine()
            CandidateResultAction.CANDIDATE_READY -> candidateStarted()
            CandidateResultAction.FAIL_CANDIDATE_START -> failCandidateStart("Ошибка запуска ByeDPI")
            CandidateResultAction.ENTER_RECOVERY_ON_TERMINAL -> {
                // F-01: the engine reached a terminal state while the candidate
                // window is open. Leave ACTIVE immediately, keep the truthful
                // outcome in the report, hide the candidate actions, and enter the
                // existing recovery without issuing another Stop — the engine is
                // already gone.
                candidateReport = if (resultCode == ByedpiEngineService.RESULT_STOPPED) {
                    "Проверка прервана: движок остановился"
                } else {
                    "Проверка прервана: движок завершился с ошибкой"
                }
                beginRecovery(candidateAlreadyStopped = true)
            }
            CandidateResultAction.CONTINUE_RECOVERY -> continueRecovery()
            CandidateResultAction.FINISH_RECOVERY -> finishRecovery()
            CandidateResultAction.FAIL_RECOVERY -> recoveryFailed()
            CandidateResultAction.IGNORE -> Unit
        }
    }

    private fun candidateStarted() {
        candidatePhase = CandidatePhase.ACTIVE
        showCandidateStatus("Временно запущен кандидат")
        showCandidateReport("")
        findViewById<Button>(R.id.report_candidate_success_button).visibility = View.VISIBLE
        findViewById<Button>(R.id.report_candidate_no_success_button).visibility = View.VISIBLE
        findViewById<Button>(R.id.cancel_candidate_button).visibility = View.VISIBLE
        setCandidateControlsLocked(true)
        val window = candidateWindowMillis()
        candidateTimer = Runnable {
            if (candidatePhase == CandidatePhase.ACTIVE) {
                candidateReport = "Время проверки истекло"
                beginRecovery()
            }
        }.also { mainHandler.postDelayed(it, window) }
    }

    private fun reportCandidate(report: String) {
        if (candidatePhase != CandidatePhase.ACTIVE) return
        candidateReport = report
        beginRecovery()
    }

    private fun cancelCandidateTest() {
        if (candidatePhase != CandidatePhase.ACTIVE) return
        candidateReport = "Проверка отменена"
        beginRecovery()
    }

    private fun failCandidateStart(reason: String) {
        candidateReport = "Кандидат не запущен: $reason"
        beginRecovery(candidateAlreadyStopped = true)
    }

    private fun beginRecovery(candidateAlreadyStopped: Boolean = false) {
        candidateTimer?.let(mainHandler::removeCallbacks)
        candidateTimer = null
        candidatePhase = CandidatePhase.RECOVERING
        persistCandidateJournal("recovering")
        findViewById<Button>(R.id.report_candidate_success_button).visibility = View.GONE
        findViewById<Button>(R.id.report_candidate_no_success_button).visibility = View.GONE
        findViewById<Button>(R.id.cancel_candidate_button).visibility = View.GONE
        setCandidateControlsLocked(true)
        showCandidateReport(candidateReport)
        showCandidateStatus("Восстановление предыдущей конфигурации")
        scheduleRecoveryTargetWarning()
        if (candidateAlreadyStopped) continueRecovery() else {
            engineStatusQueryId++
            engineStopRequested = true
            runCatching { ByedpiEngineClient.stop(this, engineCallback) }
                .onFailure { recoveryFailed() }
        }
    }

    private fun scheduleRecoveryTargetWarning() {
        recoveryTargetTimer?.let(mainHandler::removeCallbacks)
        val targetMillis = recoveryTargetMillis()
        recoveryTargetTimer = Runnable {
            if (candidatePhase == CandidatePhase.RECOVERING || candidatePhase == CandidatePhase.RESTORING ||
                candidatePhase == CandidatePhase.RECOVERY_HELD
            ) {
                val status = findViewById<TextView>(R.id.candidate_status).text
                showCandidateStatus(
                    "$status\nВосстановление ещё выполняется; целевой срок ${targetMillis / 1_000} с — не гарантия",
                )
            }
        }.also { mainHandler.postDelayed(it, targetMillis) }
    }

    private fun continueRecovery() {
        engineStopRequested = false
        waitForEngineProcessExit(
            onExited = {
                if (isTestFault(FAULT_HOLD_RECOVERY)) {
                    candidatePhase = CandidatePhase.RECOVERY_HELD
                    showCandidateStatus("Восстановление предыдущей конфигурации")
                    findViewById<Button>(R.id.retry_recovery_button).visibility = View.VISIBLE
                } else {
                    restorePriorRuntimeAfterEngineExit()
                }
            },
            onTimeout = { recoveryFailed() },
        )
    }

    private fun restorePriorRuntime() {
        waitForEngineProcessExit(
            onExited = ::restorePriorRuntimeAfterEngineExit,
            onTimeout = { recoveryFailed() },
        )
    }

    private fun restorePriorRuntimeAfterEngineExit() {
        if (!recoveryWasRunning) {
            finishRecovery()
            return
        }
        if (isTestFault(FAULT_RECOVERY_START)) {
            recoveryFailed()
            return
        }
        candidatePhase = CandidatePhase.RESTORING
        persistCandidateJournal("recovering")
        showCandidateStatus("Восстановление предыдущей конфигурации")
        if (!persistRuntimeArguments(recoveryArguments)) {
            recoveryFailed()
            return
        }
        engineStatusQueryId++
        runCatching { ByedpiEngineClient.start(this, recoveryArguments, engineCallback) }
            .onFailure {
                clearRuntimeArguments()
                recoveryFailed()
            }
    }

    private fun recoveryFailed() {
        recoveryTargetTimer?.let(mainHandler::removeCallbacks)
        recoveryTargetTimer = null
        candidatePhase = CandidatePhase.RECOVERY_FAILED
        showCandidateStatus("Не удалось восстановить предыдущую конфигурацию")
        findViewById<Button>(R.id.retry_recovery_button).visibility = View.VISIBLE
        setCandidateControlsLocked(true)
    }

    private fun retryRecovery() {
        if (candidatePhase == CandidatePhase.JOURNAL_CORRUPT) {
            findViewById<Button>(R.id.retry_recovery_button).visibility = View.GONE
            recoverInterruptedCandidateIfNeeded()
            return
        }
        if (candidatePhase == CandidatePhase.JOURNAL_CLEAR_FAILED) {
            findViewById<Button>(R.id.retry_recovery_button).visibility = View.GONE
            finishRecovery()
            return
        }
        if (candidatePhase != CandidatePhase.RECOVERY_FAILED && candidatePhase != CandidatePhase.RECOVERY_HELD) return
        findViewById<Button>(R.id.retry_recovery_button).visibility = View.GONE
        val recoveryWasHeld = candidatePhase == CandidatePhase.RECOVERY_HELD
        candidatePhase = CandidatePhase.RECOVERING
        scheduleRecoveryTargetWarning()
        if (recoveryWasHeld) {
            restorePriorRuntime()
            return
        }
        persistCandidateJournal("recovering")
        showCandidateStatus("Повторная остановка незавершённого процесса перед восстановлением")
        engineStatusQueryId++
        runCatching { ByedpiEngineClient.stop(this, engineCallback) }
            .onFailure { recoveryFailed() }
    }

    private fun finishRecovery() {
        candidateTimer?.let(mainHandler::removeCallbacks)
        candidateTimer = null
        recoveryTargetTimer?.let(mainHandler::removeCallbacks)
        recoveryTargetTimer = null
        // Persist the runtime marker for the state just recovered before retiring
        // the journal. If the prior engine was stopped, remove stale candidate argv.
        val restoredArguments = if (recoveryWasRunning) recoveryArguments else emptyList()
        if (!persistRuntimeArguments(restoredArguments)) {
            recoveryFailed()
            return
        }
        if (!clearCandidateJournal()) {
            candidatePhase = CandidatePhase.JOURNAL_CLEAR_FAILED
            showCandidateStatus("Предыдущая конфигурация восстановлена, но не удалось очистить журнал")
            findViewById<Button>(R.id.retry_recovery_button).visibility = View.VISIBLE
            setCandidateControlsLocked(true)
            return
        }
        candidatePhase = CandidatePhase.IDLE
        engineStopRequested = false
        showCandidateStatus("Предыдущая конфигурация восстановлена")
        showCandidateReport(candidateReport)
        findViewById<Button>(R.id.retry_recovery_button).visibility = View.GONE
        setCandidateControlsLocked(false)
    }

    private fun recoverInterruptedCandidateIfNeeded() {
        val preferences = getSharedPreferences(CANDIDATE_PREFS, MODE_PRIVATE)
        when (val journal = readCandidateJournal(preferences.all)) {
            CandidateJournalRead.Absent -> return
            CandidateJournalRead.Corrupt -> {
                holdCorruptCandidateJournal()
                return
            }
            is CandidateJournalRead.Valid -> {
                recoveryArguments = journal.recoveryArguments
                recoveryWasRunning = journal.recoveryWasRunning
                candidateReport = "Кандидат восстановлен после перезапуска"
                candidatePhase = CandidatePhase.RECOVERING
                showSettings()
                setCandidateControlsLocked(true)
                showCandidateReport(candidateReport)
                showCandidateStatus("Восстановление предыдущей конфигурации")
                scheduleRecoveryTargetWarning()
                engineStatusQueryId++
                runCatching { ByedpiEngineClient.stop(this, engineCallback) }
                    .onFailure { recoveryFailed() }
            }
        }
    }

    /**
     * F-02: a damaged journal must fail closed. Do not read it as "the baseline
     * was not running", do not clear runtime markers or last-good, and do not
     * claim a completed restore — surface a held, actionable error instead and
     * keep the visible Proxy state truthful with a one-shot status query.
     */
    private fun holdCorruptCandidateJournal() {
        candidatePhase = CandidatePhase.JOURNAL_CORRUPT
        candidateReport = ""
        showSettings()
        setCandidateControlsLocked(true)
        showCandidateReport(candidateReport)
        showCandidateStatus("Журнал восстановления повреждён: предыдущую конфигурацию восстановить нельзя")
        findViewById<Button>(R.id.retry_recovery_button).visibility = View.VISIBLE
        engineStatusQueryId++
        runCatching { ByedpiEngineClient.queryStatus(this, engineCallback, engineStatusQueryId) }
    }

    private fun persistCandidateJournal(phase: String): Boolean =
        getSharedPreferences(CANDIDATE_PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_JOURNAL_ACTIVE, true)
            .putString(KEY_JOURNAL_PHASE, phase)
            .putString(KEY_RECOVERY_ARGUMENTS_JSON, encodeArguments(recoveryArguments))
            .putBoolean(KEY_RECOVERY_WAS_RUNNING, recoveryWasRunning)
            .putString(KEY_CANDIDATE_ARGUMENTS_JSON, encodeArguments(candidateArguments))
            .commit()

    private fun clearCandidateJournal(): Boolean {
        if (isTestFault(FAULT_JOURNAL_CLEAR)) return false
        return getSharedPreferences(CANDIDATE_PREFS, MODE_PRIVATE).edit().clear().commit()
    }

    private fun persistRuntimeArguments(arguments: List<String>): Boolean {
        val editor = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
        if (arguments.isEmpty()) {
            editor.remove(KEY_RUNTIME_ARGUMENTS_JSON)
        } else {
            editor.putString(KEY_RUNTIME_ARGUMENTS_JSON, encodeArguments(arguments))
        }
        if (!editor.commit()) return false
        runtimeArguments = arguments.toList()
        return true
    }

    private fun clearRuntimeArguments() {
        persistRuntimeArguments(emptyList())
    }

    private fun persistSessionState(state: SessionState): Boolean {
        if (isTestFault(FAULT_LAST_GOOD_PERSIST)) return false
        val encoded = SessionStateStore.encode(state)
        return getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putString(KEY_SESSION_STATE_JSON, encoded)
            .remove(KEY_LAST_GOOD_PRESET_JSON)
            .remove(KEY_LAST_GOOD_ARGUMENTS)
            .remove(KEY_LAST_GOOD_ARGV_JSON)
            .remove(KEY_LAST_GOOD_LABEL)
            .commit()
    }

    private fun encodeArguments(arguments: List<String>): String = JSONArray(arguments).toString()

    private fun decodeArguments(encoded: String?): List<String> {
        if (encoded.isNullOrBlank()) return emptyList()
        return runCatching {
            JSONArray(encoded).let { values -> List(values.length()) { index -> values.getString(index) } }
        }.getOrDefault(emptyList())
    }

    private fun refreshCandidateActionEnabled() {
        findViewById<Button>(R.id.test_candidate_button).isEnabled =
            candidatePhase == CandidatePhase.IDLE && engineStatusKnown && !engineStopRequested &&
                !validationPending && !presetValidationPending && !isProxyStopCascadePending()
    }

    private fun setCandidateControlsLocked(locked: Boolean) {
        refreshCandidateActionEnabled()
        findViewById<EditText>(R.id.strategy_json_input).isEnabled = !locked
        findViewById<EditText>(R.id.hostlist_input).isEnabled = !locked
        findViewById<EditText>(R.id.candidate_window_seconds).isEnabled = !locked
        findViewById<EditText>(R.id.recovery_target_seconds).isEnabled = !locked
        findViewById<Button>(R.id.import_strategy_button).isEnabled = !locked
        findViewById<Button>(R.id.back_from_settings_button).isEnabled = !locked
        findViewById<Button>(R.id.domain_set_open_button).isEnabled = !locked
        findViewById<Button>(R.id.domain_set_save_button).isEnabled = !locked
        findViewById<Button>(R.id.back_from_domain_set_button).isEnabled = !locked
        findViewById<EditText>(R.id.domain_set_custom_input).isEnabled = !locked
    }

    private fun showCandidateStatus(text: String) {
        findViewById<TextView>(R.id.candidate_status).text = text
    }

    private fun showCandidateReport(text: String) {
        findViewById<TextView>(R.id.candidate_report).text = text
    }

    private fun candidateWindowMillis(): Long {
        val testWindow = if (BuildConfig.DEBUG) {
            getSharedPreferences(TEST_SEAM_PREFS, MODE_PRIVATE).takeIf { it.contains(KEY_CANDIDATE_WINDOW_MS) }
                ?.getLong(KEY_CANDIDATE_WINDOW_MS, 20_000L)
        } else null
        val input = findViewById<EditText>(R.id.candidate_window_seconds)
        val configuredSeconds = input.text.toString().toLongOrNull()?.coerceIn(1L, 300L) ?: 20L
        input.setText(configuredSeconds.toString())
        val configured = configuredSeconds * 1_000L
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putLong(KEY_CANDIDATE_TARGET_MS, configured)
            .commit()
        return testWindow?.coerceIn(100L, 300_000L) ?: configured
    }

    private fun recoveryTargetMillis(): Long {
        val input = findViewById<EditText>(R.id.recovery_target_seconds)
        val seconds = input.text.toString().toLongOrNull()?.coerceIn(1L, 300L) ?: 20L
        input.setText(seconds.toString())
        val millis = seconds * 1_000L
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putLong(KEY_RECOVERY_TARGET_MS, millis)
            .commit()
        return millis
    }

    private fun isTestFault(fault: String): Boolean = BuildConfig.DEBUG &&
        getSharedPreferences(TEST_SEAM_PREFS, MODE_PRIVATE).getString(KEY_FAULT, null) == fault

    private fun requestVpnStart() {
        if (isProxyStopCascadePending() || vpnConsentPending || vpnStartRequested) return
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_VPN_START_BLOCKED_BY_STOP, false)
            .commit()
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
        if (getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
                .getBoolean(KEY_VPN_START_BLOCKED_BY_STOP, false)
        ) {
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
            return
        }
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
        vpnStopRequested = true
        vpnConsentPending = false
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_VPN_START_BLOCKED_BY_STOP, true)
            .commit()
        vpnStartRequested = true
        runCatching { VpnModeService.stop(this, vpnCallback) }
            .onSuccess { findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopping) }
            .onFailure { failure ->
                vpnStopRequested = false
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    failure.message ?: "Не удалось запросить остановку VPN",
                )
            }
    }

    private fun startProxy() {
        if (isProxyStopCascadePending() || validationPending || presetValidationPending || engineStartRequested) return
        engineStatusQueryId++
        validationPending = true
        engineStopRequested = false
        refreshCandidateActionEnabled()
        val requestGeneration = ++startGeneration
        val arguments = activeArguments.toList()
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_starting)
        findViewById<TextView>(R.id.validation_error).text = ""

        if (activeArgumentsValidated) {
            validationPending = false
            launchEngine(arguments, requestGeneration)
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
                        launchEngine(arguments, requestGeneration)
                    }
                    is ByedpiValidatorClient.ValidationResult.Rejected -> showStartFailure(validation.reason)
                    is ByedpiValidatorClient.ValidationResult.Failed -> showStartFailure(validation.reason)
                }
            }
        }
    }

    private fun launchEngine(arguments: List<String>, requestGeneration: Int) {
        // A stopped engine is a one-shot process: its native globals cannot be reused.
        // The stop callback can arrive just before the service's delayed process exit, so
        // do not send START into that terminal service instance and lose an immediate restart.
        waitForEngineProcessExit(
            onExited = {
                if (requestGeneration != startGeneration || isFinishing || isDestroyed) return@waitForEngineProcessExit
                if (!persistRuntimeArguments(arguments)) {
                    showStartFailure("Не удалось сохранить аргументы запуска ByeDPI")
                    return@waitForEngineProcessExit
                }
                try {
                    engineStatusQueryId++
                    ByedpiEngineClient.start(this, arguments, engineCallback)
                    engineStartRequested = true
                    engineStatusKnown = true
                    refreshCandidateActionEnabled()
                } catch (failure: RuntimeException) {
                    engineStartRequested = false
                    clearRuntimeArguments()
                    showStartFailure(failure.message ?: "Не удалось запросить запуск ByeDPI")
                }
            },
            onTimeout = {
                if (requestGeneration == startGeneration) {
                    engineStartRequested = false
                    clearRuntimeArguments()
                    showStartFailure("Изолированный процесс ByeDPI не завершился перед повторным запуском")
                }
            },
        )
    }

    private fun showStartFailure(reason: String) {
        engineStartRequested = false
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
        findViewById<TextView>(R.id.validation_error).text = reason
    }

    private fun stopProxy() {
        startGeneration++
        validationPending = false
        if (!isProxyStopCascadePending()) {
            val saved = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
                .putBoolean(KEY_PROXY_STOP_CASCADE_PENDING, true)
                .putBoolean(KEY_PROXY_STOP_ENGINE_PHASE, false)
                .putBoolean(KEY_VPN_START_BLOCKED_BY_STOP, true)
                .commit()
            if (!saved) {
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                findViewById<TextView>(R.id.validation_error).text = "Не удалось сохранить ожидающую остановку VPN"
                return
            }
        }
        // A repeated explicit Stop is also the recovery action if the prior service
        // command or its callback was lost; service-side STOPPING deduplicates nativeStop.
        engineStopRequested = false
        refreshCandidateActionEnabled()
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopping)
        // Always re-query service-owned state: Activity-local flags and the static
        // isActive hint do not survive process recreation reliably. Persisting the
        // cascade before dispatch makes onResume able to continue it after recreation.
        requestVpnStatusForProxyCascade()
    }

    private fun isProxyStopCascadePending(): Boolean =
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
            .getBoolean(KEY_PROXY_STOP_CASCADE_PENDING, false)

    private fun isProxyStopCascadeEnginePhase(): Boolean =
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
            .getBoolean(KEY_PROXY_STOP_ENGINE_PHASE, false)

    private fun clearProxyStopCascade() {
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .remove(KEY_PROXY_STOP_CASCADE_PENDING)
            .remove(KEY_PROXY_STOP_ENGINE_PHASE)
            .commit()
    }

    private fun requestVpnStatusForProxyCascade() {
        val queryId = ++vpnStatusQueryId
        runCatching { VpnModeService.queryStatus(this, vpnCallback, queryId) }
            .onFailure { failure ->
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    failure.message ?: "Не удалось проверить состояние VPN; повторите остановку Proxy",
                )
            }
    }

    private fun requestVpnStopForProxyCascade() {
        vpnStopRequested = true
        findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopping)
        runCatching { VpnModeService.stop(this, vpnCallback) }
            .onFailure { failure ->
                vpnStopRequested = false
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    failure.message ?: "Не удалось запросить остановку VPN; повторите остановку Proxy",
                )
            }
    }

    private fun stopProxyEngineAfterVpnTerminal() {
        if (!isProxyStopCascadePending()) return
        val saved = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).edit()
            .putBoolean(KEY_PROXY_STOP_ENGINE_PHASE, true)
            .commit()
        if (!saved) {
            findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
            findViewById<TextView>(R.id.validation_error).text = "VPN остановлен, но состояние каскада не сохранено; повторите остановку Proxy"
            return
        }
        dispatchProxyEngineStop()
    }

    private fun dispatchProxyEngineStop() {
        if (engineStopRequested) return
        engineStopRequested = true
        engineStatusQueryId++
        refreshCandidateActionEnabled()
        findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_stopping)
        runCatching { ByedpiEngineClient.stop(this, engineCallback) }
            .onFailure { failure ->
                engineStopRequested = false
                refreshCandidateActionEnabled()
                findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                findViewById<TextView>(R.id.validation_error).text =
                    failure.message ?: "Не удалось запросить остановку Proxy; повторите действие"
            }
    }

    private fun logPresetImport(message: String) {
        if (BuildConfig.DEBUG) Log.i("PresetImport", message)
    }

    /** Explicit Import validates the typed configuration before promoting it to persisted last-good. */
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
                    // The pinned engine starts on any flag mixture; an unsupported TCP_MD5SIG
                    // only skips fake packets at runtime (logged by the engine) and never
                    // blocks the rest of the strategy — report the degradation, do not gate.
                    notices += getString(R.string.capability_degraded_warning)
                }
                notices += getString(R.string.native_validation_pending)
                errorView.text = notices.joinToString("\n")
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
                        if (generation != presetValidationGeneration || isFinishing || isDestroyed) {
                            logPresetImport(
                                "callback-discarded generation=$generation currentGeneration=$presetValidationGeneration " +
                                    "finishing=$isFinishing destroyed=$isDestroyed result=${validation.javaClass.simpleName}",
                            )
                            return@post
                        }
                        presetValidationPending = false
                        logPresetImport("validation-complete generation=$generation result=${validation.javaClass.simpleName}")
                        when (validation) {
                            is ByedpiValidatorClient.ValidationResult.Accepted -> {
                                val activeLabel = configuration.summary()
                                val persisted = persistSessionState(SessionState(input, hostlist.domains))
                                logPresetImport(
                                    "last-good-commit generation=$generation committed=$persisted argvCount=${arguments.size}",
                                )
                                if (!persisted) {
                                    errorView.setText(R.string.last_good_persist_failed)
                                    return@post
                                }
                                activeArguments = arguments
                                activeArgumentsValidated = true
                                activePreset = preset
                                renderSessionState(input, hostlist.domains.joinToString("\n"), activeLabel)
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
        if (!validationPending && !presetValidationPending && candidatePhase == CandidatePhase.IDLE) {
            engineStatusKnown = false
            refreshCandidateActionEnabled()
            val queryId = ++engineStatusQueryId
            runCatching { ByedpiEngineClient.queryStatus(this, engineCallback, queryId) }
                .onFailure {
                    findViewById<TextView>(R.id.proxy_status).setText(R.string.proxy_start_failed)
                    refreshCandidateActionEnabled()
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
        controller.detachListener(controllerListener)
        tgController.detachListener(tgControllerListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let { callback ->
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
            }
            backInvokedCallback = null
        }
        startGeneration++
        presetValidationGeneration++
        candidateGeneration++
        engineExitWaitGeneration++
        candidateTimer?.let(mainHandler::removeCallbacks)
        candidateTimer = null
        recoveryTargetTimer?.let(mainHandler::removeCallbacks)
        recoveryTargetTimer = null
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
        const val CONFIG_PREFS = "byedpi.configuration"
        const val KEY_SESSION_STATE_JSON = "session_state_json"
        const val KEY_LAST_GOOD_PRESET_JSON = "last_good_preset_json"
        const val KEY_TG_CONFIG_JSON = "tg_relay_config_json"
        const val KEY_LAST_GOOD_ARGUMENTS = "last_good_arguments"
        const val KEY_LAST_GOOD_ARGV_JSON = "last_good_argv_json"
        const val KEY_RUNTIME_ARGUMENTS_JSON = "runtime_arguments_json"
        const val KEY_PROXY_STOP_CASCADE_PENDING = "proxy_stop_cascade_pending"
        const val KEY_PROXY_STOP_ENGINE_PHASE = "proxy_stop_cascade_engine_phase"
        const val KEY_VPN_START_BLOCKED_BY_STOP = "vpn_start_blocked_by_stop"
        const val KEY_LAST_GOOD_LABEL = "last_good_label"
        const val KEY_CANDIDATE_TARGET_MS = "candidate_target_ms"
        const val KEY_RECOVERY_TARGET_MS = "recovery_target_ms"
        const val DEFAULT_CANDIDATE_TARGET_MS = 20_000L
        const val DEFAULT_RECOVERY_TARGET_MS = 20_000L
        const val CANDIDATE_PREFS = "byedpi.candidate.journal"
        const val TEST_SEAM_PREFS = "byedpi.candidate.test"
        const val KEY_FAULT = "fault"
        const val KEY_CANDIDATE_WINDOW_MS = "candidate_window_ms"
        const val FAULT_CANDIDATE_START = "candidate-start"
        const val FAULT_RECOVERY_START = "recovery-start"
        const val FAULT_HOLD_RECOVERY = "hold-recovery"
        const val FAULT_LAST_GOOD_PERSIST = "last-good-persist"
        const val FAULT_JOURNAL_CLEAR = "journal-clear"
        const val ENGINE_EXIT_POLL_INTERVAL_MS = 50L
        const val ENGINE_EXIT_WAIT_ATTEMPTS = 60
    }
}
