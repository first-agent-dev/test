package io.github.firstagentdev.byezapret

import android.app.Activity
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
import android.graphics.Typeface
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.TextView
import android.view.View
import android.text.Editable
import android.text.TextWatcher
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** Main screen; every Proxy start is validated and owned by the isolated ByeDPI service. */
/** Extra for MainActivity's contentIntent: which panel to open on create (CT-I05-3.3). */
internal const val EXTRA_OPEN_PANEL = "open_panel"
internal const val PANEL_FEEDBACK = "feedback"

class MainActivity : Activity() {
    private val orchestrator: EngineOrchestrator?
        get() = AppContainer.orchestrator
    private val orchestratorListener: (DpiUiState) -> Unit = { state ->
        syncVpnFlagsFromState(state)
        renderControllerState(state)
    }
    private var lastRenderedProxyPhase: ProxyUiPhase? = null
    private var lastRenderedValidationError: String? = null
    private var lastRenderedVpnPhase: Int = R.string.vpn_stopped
    private var lastSyncedVpnPhase: VpnUiPhase? = null
    private val tgController: TgController = TgControllerHolder.controller
    private val tgControllerListener: (TgUiState) -> Unit = { state -> renderTgState(state) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val validationExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "byedpi-start-validation").apply { isDaemon = true }
    }
    private var presetValidationPending = false
    private var activeArguments = ByedpiEngineClient.neutralDefaultArguments()
    private var activePreset: ByeDpiPreset? = null
    private lateinit var domainSetStore: DomainSetStore
    private var domainSetDraftGroups: List<DomainGroup> = emptyList()
    private var domainSetPrevious: DomainSetSelection? = null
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
    private var vpnConsentPending = false
    private var vpnStartRequested = false
    private var vpnStopRequested = false
    private var vpnTerminalObserved = false
    private var vpnRunId = 0L
    private var replaceExistingVpn = false
    private var presetValidationGeneration = 0
    private var vpnStatusQueryId = 0L

    private val vpnCallback = VpnActivityReceiver(this, mainHandler)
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
        // A user-flow query re-registers this receiver over the cascade's slot
        // (VpnModeService keeps a single last-wins callback), so a VPN terminal can
        // land here mid stop-cascade — forward it; onVpnCascadeResult is state-guarded
        // (AWAITING_VPN_TERMINAL/RESUMING_CASCADE only), so AndroidVpnCascade delivery
        // stays idempotent (first terminal dispatches, the rest are no-ops).
        if (isProxyStopCascadePending()) {
            orchestrator?.onVpnCascadeResult(resultCode)
        }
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
        findViewById<Button>(R.id.open_bye_dpi_settings_button).setOnClickListener { showSettings() }
        findViewById<Button>(R.id.back_from_settings_button).setOnClickListener { showHome() }
        findViewById<Button>(R.id.back_from_domain_set_button).setOnClickListener { goTo(SettingsMergeUi.Action.Back) }
        findViewById<Button>(R.id.strategy_editor_open_button).setOnClickListener { goTo(SettingsMergeUi.Action.OpenStrategyEditor) }
        findViewById<Button>(R.id.domain_editor_open_button).setOnClickListener { goTo(SettingsMergeUi.Action.OpenDomainEditor) }
        findViewById<Button>(R.id.back_from_strategy_editor_button).setOnClickListener { goTo(SettingsMergeUi.Action.Back) }
        findViewById<Button>(R.id.strategy_editor_add_clipboard_button).setOnClickListener { addStrategyFromClipboard() }
        findViewById<Button>(R.id.strategy_editor_reset_button).setOnClickListener { confirmResetStrategies() }
        findViewById<Button>(R.id.feedback_open_button).setOnClickListener { showFeedback() }
        findViewById<Button>(R.id.back_from_feedback_button).setOnClickListener { showHome() }
        findViewById<EditText>(R.id.domain_set_custom_input).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) {
                updateDomainSetPreview()
                maybeAutosaveDomainSet()
            }
        })
        findViewById<EditText>(R.id.strategy_json_input).addTextChangedListener(previewInvalidatingWatcher)
        findViewById<EditText>(R.id.hostlist_input).addTextChangedListener(previewInvalidatingWatcher)
        // UX-R3: hostlist-поле раскрывается по тапу на заголовок (не загромождает UI).
        findViewById<TextView>(R.id.hostlist_section_header).setOnClickListener { toggleHostlistDetail() }
        domainSetStore = DomainSetStore(FileDomainSetPersistence(java.io.File(filesDir, "domain-sets.json")))
        // Q62: черновик обязан существовать до первого TextWatcher-события —
        // восстановление view-state при реконструкции стреляет в custom-поле
        // раньше, чем настройки хоть раз отрисовались.
        domainSetDraftGroups = storedDomainSelection().groups
        loadLastGoodConfiguration()
        orchestrator?.attachListener(orchestratorListener)
        // Notification contentIntent (CT-I05-3.3): open straight into feedback_panel.
        if (intent?.getStringExtra(EXTRA_OPEN_PANEL) == PANEL_FEEDBACK) showFeedback()
        tgController.attachListener(tgControllerListener)
        val initialTgConfig = loadOrCreateTgConfig()
        bindTgSettingsInputs(initialTgConfig)
        tgController.syncWithServiceActive(TgRelayService.isActive, initialTgConfig.port)
        ensureNotificationPermission()
        if (VpnModeService.isActive) {
            vpnStartRequested = true
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_running)
        }
    }

    private fun renderControllerState(state: DpiUiState) {
        if (state.activeStrategyLabel.isNotBlank()) {
            findViewById<TextView>(R.id.strategy_preview_label).text = state.activeStrategyLabel
        }
        if (state.proxyPhase != lastRenderedProxyPhase) {
            val statusText = when (state.proxyPhase) {
                ProxyUiPhase.STOPPED -> getString(R.string.proxy_stopped)
                ProxyUiPhase.VALIDATING, ProxyUiPhase.STARTING -> getString(R.string.proxy_starting)
                ProxyUiPhase.RUNNING -> getString(R.string.proxy_running, ByedpiEngineClient.REVISION)
                ProxyUiPhase.STOPPING -> getString(R.string.proxy_stopping)
                ProxyUiPhase.FAILED -> getString(R.string.proxy_start_failed)
                ProxyUiPhase.UNKNOWN -> null
            }
            if (statusText != null) {
                findViewById<TextView>(R.id.proxy_status).text = statusText
            }
            lastRenderedProxyPhase = state.proxyPhase
        }
        val error = state.validationError.ifBlank { state.proxyError ?: "" }
        if (error != lastRenderedValidationError) {
            findViewById<TextView>(R.id.validation_error).text = error
            lastRenderedValidationError = error
        }
        // vpn_status tracks the service-published phase (change-tracked so the
        // user-flow's imperative consent/start/stop writes are never clobbered;
        // FAILED carries no message in the DTO — the callback renders it).
        val vpnText = when (state.vpnPhase) {
            VpnUiPhase.STARTING -> R.string.vpn_starting
            VpnUiPhase.RUNNING -> R.string.vpn_running
            VpnUiPhase.STOPPING -> R.string.vpn_stopping
            VpnUiPhase.STOPPED -> R.string.vpn_stopped
            VpnUiPhase.UNKNOWN, VpnUiPhase.CONSENT_PENDING, VpnUiPhase.FAILED -> 0
        }
        if (vpnText != 0 && vpnText != lastRenderedVpnPhase) {
            findViewById<TextView>(R.id.vpn_status).setText(vpnText)
            lastRenderedVpnPhase = vpnText
        }
        // STEP-I05-5.4: открытые панели перерисовываются из того же sticky state.
        if (settingsScreen == SettingsMergeUi.Screen.Settings) {
            renderStrategyPoolStatus()
        }
        if (findViewById<View>(R.id.feedback_panel).visibility == View.VISIBLE) {
            renderFeedback()
        }
    }

    /**
     * D-88 (STEP-I05-2.2 device regression): the stop-cascade delivers its VPN results
     * through [AndroidVpnCascade]'s own receiver, so [handleVpnResult] never sees the
     * cascade terminal and the user-flow flag cluster went stale (vpnStartRequested
     * stuck true → requestVpnStart silently returned). Mirror handleVpnResult's flag
     * mutations on every phase change — the same updates BASE got by running those
     * branches on cascade results. First emission is a baseline only (onCreate already
     * initialized the flags imperatively).
     */
    private fun syncVpnFlagsFromState(state: DpiUiState) {
        val previous = lastSyncedVpnPhase
        lastSyncedVpnPhase = state.vpnPhase
        if (previous == null || previous == state.vpnPhase) return
        when (state.vpnPhase) {
            VpnUiPhase.STARTING, VpnUiPhase.RUNNING -> {
                vpnConsentPending = false
                vpnStartRequested = true
            }
            VpnUiPhase.STOPPING -> {
                vpnStopRequested = true
                vpnStartRequested = true
            }
            VpnUiPhase.STOPPED, VpnUiPhase.FAILED -> {
                vpnTerminalObserved = true
                vpnStopRequested = false
                vpnConsentPending = false
                vpnStartRequested = false
            }
            VpnUiPhase.UNKNOWN, VpnUiPhase.CONSENT_PENDING -> Unit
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

    // ---------- STEP-I05-5.4: merged settings navigation (UX-P1/Q60) ----------

    private var settingsScreen = SettingsMergeUi.Screen.Home
    private var strategyEditorState = SettingsMergeUi.EditorState(emptyList())
    private var domainSetSuppressAutosave = false

    private val userListStore by lazy {
        UserStrategyListStore(
            SharedPrefsUserStrategyListPersistence(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)),
        )
    }

    private fun goTo(action: SettingsMergeUi.Action) {
        settingsScreen = SettingsMergeUi.reduce(settingsScreen, action)
        renderScreen()
    }

    private fun renderScreen() {
        findViewById<View>(R.id.home_panel).visibility =
            if (settingsScreen == SettingsMergeUi.Screen.Home) View.VISIBLE else View.GONE
        findViewById<View>(R.id.byedpi_settings_panel).visibility =
            if (settingsScreen == SettingsMergeUi.Screen.Settings) View.VISIBLE else View.GONE
        findViewById<View>(R.id.strategy_editor_panel).visibility =
            if (settingsScreen == SettingsMergeUi.Screen.StrategyEditor) View.VISIBLE else View.GONE
        findViewById<View>(R.id.domain_set_panel).visibility =
            if (settingsScreen == SettingsMergeUi.Screen.DomainEditor) View.VISIBLE else View.GONE
        when (settingsScreen) {
            SettingsMergeUi.Screen.Settings -> renderSettingsSections()
            SettingsMergeUi.Screen.StrategyEditor -> renderStrategyEditor()
            SettingsMergeUi.Screen.DomainEditor -> renderDomainEditor()
            SettingsMergeUi.Screen.Home -> Unit
        }
    }

    private fun showSettings() = goTo(SettingsMergeUi.Action.OpenSettings)

    private fun showHome() {
        findViewById<View>(R.id.feedback_panel).visibility = View.GONE
        settingsScreen = SettingsMergeUi.Screen.Home
        renderScreen()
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
        val feedbackOpen = findViewById<View>(R.id.feedback_panel).visibility == View.VISIBLE
        if (feedbackOpen) {
            showHome()
        } else if (settingsScreen == SettingsMergeUi.Screen.Home) {
            finish()
        } else {
            goTo(SettingsMergeUi.Action.Back)
        }
    }

    @Deprecated("Use OnBackInvokedCallback on API 33 and newer")
    override fun onBackPressed() {
        navigateBack()
    }

    private fun renderStrategyPool() {
        val container = findViewById<LinearLayout>(R.id.settings_strategy_list)
        container.removeAllViews()
        val entries = userListStore.load()
        val active = StrategyPoolUi.activeRow(entries, activeStrategyLine())
        StrategyPoolUi.rowsFrom(entries).forEach { row ->
            val view = TextView(this)
            view.text = row.anchor
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            view.textSize = 14f
            view.setPadding(0, 12, 0, 12)
            if (row.number - 1 == active) {
                view.setTypeface(null, Typeface.BOLD)
            }
            // UX-R3: мгновенная обратная связь тапа — ripple-фон + короткая вспышка.
            val ripple = TypedValue()
            if (theme.resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                view.setBackgroundResource(ripple.resourceId)
            }
            view.setOnClickListener { tapped ->
                tapped.animate().cancel()
                tapped.alpha = 0.55f
                tapped.animate().alpha(1f).setDuration(160L).start()
                onPoolRowTap(row.number - 1)
            }
            container.addView(view)
        }
        renderStrategyPoolStatus()
    }

    private fun renderStrategyPoolStatus() {
        val state = orchestrator?.uiState ?: return
        // UX-L1: статус якорит активную строку пула (#N sourceLine), а не engine-метку.
        val anchor = StrategyPoolUi.statusAnchor(userListStore.load(), activeStrategyLine())
        val status = state.validationError.ifBlank {
            if (anchor.isNotEmpty()) "Активна: $anchor" else ""
        }
        findViewById<TextView>(R.id.strategy_pool_status).text = status
    }

    /** UX-L2: тап по строке пула — выбор/применение стратегии с текущим hostlist. */
    private fun onPoolRowTap(index: Int) {
        val statusView = findViewById<TextView>(R.id.strategy_pool_status)
        val hostlist = when (
            val parsed = ByedpiHostlist.parse(findViewById<EditText>(R.id.hostlist_input).text.toString())
        ) {
            is HostlistResult.Accepted -> parsed.hostlist.domains
            is HostlistResult.Rejected -> {
                statusView.text = "Hostlist отклонён: ${parsed.reason}"
                return
            }
        }
        val session = StrategyPoolUi.stateForTap(userListStore.load(), index, hostlist)
        if (session == null) {
            Log.w("StrategyPool", "pool tap ignored: row $index out of range")
            return
        }
        when (
            val materialized = SessionStateStore.materialize(session, ByedpiEngineClient.neutralDefaultArguments())
        ) {
            is SessionMaterializeResult.Invalid -> statusView.text = materialized.reason
            is SessionMaterializeResult.Materialized -> {
                if (!persistSessionState(materialized.state)) {
                    statusView.text = "Не удалось сохранить выбранную стратегию"
                    findViewById<TextView>(R.id.validation_error).setText(R.string.last_good_persist_failed)
                    return
                }
                activeArguments = materialized.argv
                orchestrator?.setPreset(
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
                // Паритет со старым импорт-флоу: warnings/notice парсера — на видимую поверхность.
                findViewById<TextView>(R.id.validation_error).text =
                    materialized.preset.warnings.joinToString("\n")
                renderStrategyPoolStatus()
            }
        }
    }

    private fun showFeedback() {
        findViewById<View>(R.id.home_panel).visibility = View.GONE
        findViewById<View>(R.id.feedback_panel).visibility = View.VISIBLE
        renderFeedback()
    }

    private fun renderFeedback() {
        val state = orchestrator?.uiState
        val runId = state?.activeRunId ?: 0L
        val line = activeStrategyLine()
        val label = state?.activeStrategyLabel?.takeIf { candidate -> candidate.isNotBlank() }
            ?: line
            ?: getString(R.string.feedback_no_active)
        findViewById<TextView>(R.id.feedback_strategy_label).text = label
        val container = findViewById<LinearLayout>(R.id.feedback_rows_container)
        container.removeAllViews()
        if (runId <= 0L || line == null) return
        val selection = activeDomainSelection()
        val rows = selection.groups.filter { group -> group.enabled }
            .map { group -> group.id to group.name }
            .toMutableList()
        if (selection.customDomains.isNotEmpty()) {
            rows += "custom" to getString(R.string.feedback_custom_group)
        }
        val votes = feedbackStore().votesForStrategy(strategyHashOf(line))
        rows.forEach { (groupId, groupName) ->
            container.addView(feedbackRowView(groupId, groupName, votes[groupId], runId))
        }
    }

    private fun feedbackRowView(group: String, label: String, vote: FeedbackVote?, runId: Long): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val labelView = TextView(this).apply {
            text = label
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val up = Button(this).apply {
            text = "👍"
            alpha = if (vote == FeedbackVote.CONFIRMED) 1f else 0.45f
            setOnClickListener { toggleFeedback(group, FeedbackVote.CONFIRMED, runId) }
        }
        val down = Button(this).apply {
            text = "👎"
            alpha = if (vote == FeedbackVote.REJECTED) 1f else 0.45f
            setOnClickListener { toggleFeedback(group, FeedbackVote.REJECTED, runId) }
        }
        row.addView(labelView)
        row.addView(up)
        row.addView(down)
        return row
    }

    private fun toggleFeedback(group: String, vote: FeedbackVote, runId: Long) {
        val line = activeStrategyLine() ?: return
        val record = feedbackRecordFor(
            sessionRunId = runId,
            timestamp = System.currentTimeMillis(),
            strategyLine = line,
            group = group,
            vote = vote,
            networkType = currentNetworkType(this),
            activeDomainSetHash = StrategyScope.effectiveHash(
                activeDomainSelection().activeDomainSetHash,
                activeStrategyLine().orEmpty(),
            ),
            engineRevision = ByedpiEngineClient.REVISION,
        )
        feedbackStore().toggle(record)
        renderFeedback()
    }

    private fun feedbackStore() = DpiFeedbackStore(
        SharedPrefsFeedbackPersistence(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)),
    )

    private fun activeStrategyLine(): String? = when (
        val read = SharedSessionStateWriter(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)).read()
    ) {
        is SessionLoadResult.Valid -> read.state.strategyLine
        else -> null
    }

    private fun activeDomainSelection(): DomainSetSelection = when (
        val read = domainSetStore.load()
    ) {
        is DomainSetRead.Valid -> read.selection
        else -> DomainSetStore.selectionOf(DomainSetDefaults.groups())
    }

    private fun storedDomainSelection(): DomainSetSelection = when (val read = domainSetStore.load()) {
        is DomainSetRead.Valid -> read.selection
        DomainSetRead.Corrupt -> {
            findViewById<TextView>(R.id.settings_domain_status).text =
                "Сохранённый список доменов повреждён — используются группы по умолчанию"
            DomainSetStore.selectionOf(DomainSetDefaults.groups())
        }
        DomainSetRead.Absent -> DomainSetStore.selectionOf(DomainSetDefaults.groups())
    }

    private fun renderDomainEditor() {
        val stored = storedDomainSelection()
        domainSetPrevious = stored
        domainSetDraftGroups = stored.groups
        domainSetSuppressAutosave = true
        findViewById<EditText>(R.id.domain_set_custom_input).setText(stored.customDomains.joinToString("\n"))
        domainSetSuppressAutosave = false
        updateDomainSetPreview()
    }

    /** UX-P1 (2б): автосейв-решение (чистая функция) против СВЕЖЕГО store; откат при apply в полёте (F1). */
    private fun maybeAutosaveDomainSet() {
        if (domainSetSuppressAutosave) return
        val draft = collectDomainSetDraft()
        val errors = domainSetStore.validate(draft)
        val stored = storedDomainSelection()
        when (SettingsMergeUi.autosaveAction(draft, stored, errors.isNotEmpty(), presetValidationPending)) {
            SettingsMergeUi.AutosaveAction.Persist -> saveDomainSet()
            SettingsMergeUi.AutosaveAction.CancelPending -> {
                // F1: revert во время apply — отменяем устаревший колбэк, иначе store
                // перепишется на старое значение, а UI уже показывает откат.
                presetValidationGeneration++
                presetValidationPending = false
            }
            SettingsMergeUi.AutosaveAction.Skip -> Unit
        }
    }

    private fun renderSettingsSections() {
        renderStrategyPool()
        renderDomainGroups()
    }

    private fun renderDomainGroups() {
        val stored = storedDomainSelection()
        domainSetPrevious = stored
        domainSetDraftGroups = stored.groups
        val container = findViewById<LinearLayout>(R.id.settings_domain_groups)
        container.removeAllViews()
        stored.groups.forEach { group ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val checkbox = CheckBox(this).apply {
                isChecked = group.enabled
                setOnCheckedChangeListener { _, checked ->
                    domainSetDraftGroups = domainSetDraftGroups.map { current ->
                        if (current.id == group.id) current.copy(enabled = checked) else current
                    }
                    maybeAutosaveDomainSet()
                }
            }
            val label = TextView(this).apply {
                text = group.name
                textSize = 15f
                setPadding(8, 12, 24, 12)
                setOnClickListener { toggleGroupDetail(row) }
            }
            head.addView(checkbox)
            head.addView(label)
            val detail = TextView(this).apply {
                text = group.includeDomains.joinToString("\n")
                textSize = 13f
                visibility = View.GONE
                setPadding(48, 0, 24, 12)
            }
            row.addView(head)
            row.addView(detail)
            container.addView(row)
        }
    }

    private fun toggleHostlistDetail() {
        val field = findViewById<View>(R.id.hostlist_input)
        field.visibility = if (field.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    private fun toggleGroupDetail(row: LinearLayout) {
        val detail = row.getChildAt(1) as? TextView ?: return
        detail.visibility = if (detail.visibility == View.VISIBLE) View.GONE else View.VISIBLE
    }

    // ---------- STEP-I05-5.4: strategy list editor (UX-P1 2а) ----------

    private fun renderStrategyEditor() {
        strategyEditorState = SettingsMergeUi.tapOutside(
            SettingsMergeUi.EditorState(userListStore.load()),
        )
        // F4: render задаёт чистое состояние экрана — без устаревших ошибок прошлого входа.
        findViewById<TextView>(R.id.strategy_editor_status).text = ""
        val container = findViewById<LinearLayout>(R.id.strategy_editor_list)
        container.removeAllViews()
        StrategyPoolUi.rowsFrom(strategyEditorState.entries).forEachIndexed { index, row ->
            val view = TextView(this)
            view.text = row.anchor
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            view.textSize = 14f
            view.setPadding(0, 12, 0, 12)
            view.setOnClickListener { showStrategyRowPopup(it, index) }
            container.addView(view)
        }
    }

    private fun showStrategyRowPopup(anchor: View, index: Int) {
        strategyEditorState = SettingsMergeUi.tapRow(strategyEditorState, index)
        val popup = PopupMenu(this, anchor)
        popup.menu.add(0, 1, 0, "Изменить")
        popup.menu.add(0, 2, 1, "Удалить")
        popup.setOnDismissListener { strategyEditorState = SettingsMergeUi.tapOutside(strategyEditorState) }
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                1 -> {
                    promptStrategyReplace(index)
                    true
                }
                2 -> {
                    strategyEditorState = SettingsMergeUi.deleteSelected(strategyEditorState)
                    persistStrategyEditor()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun promptStrategyReplace(index: Int) {
        val input = EditText(this)
        input.setText(strategyEditorState.entries[index].sourceLine)
        input.setSelection(input.text.length)
        AlertDialog.Builder(this)
            .setTitle("Изменить стратегию")
            .setView(input)
            .setPositiveButton("Применить") { _, _ ->
                val result = SettingsMergeUi.replaceSelected(
                    SettingsMergeUi.tapRow(strategyEditorState, index),
                    input.text.toString(),
                )
                if (result.popup is SettingsMergeUi.PopupState.Open) {
                    strategyEditorState = SettingsMergeUi.tapOutside(result)
                    findViewById<TextView>(R.id.strategy_editor_status).text =
                        "Стратегия не распознана — строка не изменена"
                } else {
                    strategyEditorState = result
                    persistStrategyEditor()
                }
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun addStrategyFromClipboard() {
        val clipboard = getSystemService(ClipboardManager::class.java)
        val text = clipboard?.primaryClip
            ?.takeIf { it.itemCount > 0 }
            ?.getItemAt(0)
            ?.coerceToText(this)
            ?.toString()
        if (text.isNullOrBlank()) {
            findViewById<TextView>(R.id.strategy_editor_status).text = "Буфер обмена пуст"
            return
        }
        when (val result = SettingsMergeUi.addFromClipboard(strategyEditorState.entries, text)) {
            is SettingsMergeUi.ClipboardAdd.Added -> {
                strategyEditorState = SettingsMergeUi.EditorState(result.entries)
                persistStrategyEditor()
            }
            is SettingsMergeUi.ClipboardAdd.Rejected -> {
                findViewById<TextView>(R.id.strategy_editor_status).text =
                    "Стратегия отклонена: " + result.message
            }
        }
    }

    private fun confirmResetStrategies() {
        AlertDialog.Builder(this)
            .setTitle("Сбросить список стратегий?")
            .setMessage("Текущий список будет заменён стандартным списком, зашитым в приложение. Ваши изменения будут потеряны.")
            .setPositiveButton("Сбросить") { _, _ ->
                strategyEditorState = SettingsMergeUi.EditorState(SettingsMergeUi.resetToDefaults())
                persistStrategyEditor()
            }
            .setNegativeButton("Отмена", null)
            .show()
    }

    private fun persistStrategyEditor() {
        if (!userListStore.save(strategyEditorState.entries)) {
            findViewById<TextView>(R.id.strategy_editor_status).text = "Не удалось сохранить список стратегий"
            return
        }
        findViewById<TextView>(R.id.strategy_editor_status).text = ""
        renderStrategyEditor()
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
            findViewById<TextView>(R.id.settings_domain_status).text = "Не сохранено: исправьте отметки и домены"
            return
        }
        val preset = activePreset
        if (preset == null) {
            findViewById<TextView>(R.id.settings_domain_status).text =
                "Сначала импортируйте стратегию ByeDPI в настройках"
            return
        }
        val (arguments, configuration) = when (val composed = domainSetStore.compose(draft, preset)) {
            is ComposeResult.Rejected -> {
                findViewById<TextView>(R.id.settings_domain_status).text =
                    "Не сохранено: ${composed.error.message}"
                return
            }
            is ComposeResult.Composed ->
                composed.argv + ByedpiEngineClient.neutralDefaultArguments() to composed.configuration
        }
        val status = findViewById<TextView>(R.id.settings_domain_status)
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
                        // F1: база для computeDiff/автосейва = реально сохранённое состояние.
                        domainSetPrevious = draft
                        val hostlist = configuration.hostlist
                        activeArguments = arguments
                        activePreset = preset
                        val activeLabel = configuration.summary()
                        if (!persistSessionState(SessionState(preset.sourceLine, hostlist.domains))) {
                            status.text = "Не удалось сохранить конфигурацию ByeDPI"
                            return@post
                        }
                        orchestrator?.setPreset(activeLabel, arguments, validated = true)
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
        val hasLegacy = preferences.contains(SessionStateStore.KEY_LAST_GOOD_ARGV_JSON) ||
            preferences.contains(SessionStateStore.KEY_LAST_GOOD_ARGUMENTS)
        val session = when (
            val decoded = SessionStateStore.decode(preferences.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null))
        ) {
            is SessionLoadResult.Valid -> decoded.state
            is SessionLoadResult.Corrupt -> {
                invalidateLoadedSession(decoded.reason)
                return
            }
            SessionLoadResult.Absent -> when (
                val legacy = PresetStore.decode(
                    rawJson = preferences.getString(SessionStateStore.KEY_LAST_GOOD_PRESET_JSON, null),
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
                orchestrator?.setPreset(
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
    }

    private fun invalidateLoadedSession(reason: String) {
        activeArguments = ByedpiEngineClient.neutralDefaultArguments()
        orchestrator?.setPreset(
            label = getString(R.string.active_strategy_default),
            arguments = activeArguments,
            validated = false,
            warning = reason,
        )
        findViewById<TextView>(R.id.strategy_preview_label).setText(R.string.active_strategy_default)
        findViewById<TextView>(R.id.validation_error).text = reason
        activePreset = null
    }

    private fun persistSessionState(state: SessionState): Boolean {
        if (isTestFault(FAULT_LAST_GOOD_PERSIST)) return false
        // Shared writer (STEP-I05-3.1(d)): one commit-checked path for UI import and
        // the orchestrator's promote-on-READY (legacy last-good keys removed inside).
        return SharedSessionStateWriter(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)).write(state)
    }

    private fun isTestFault(fault: String): Boolean = BuildConfig.DEBUG &&
        getSharedPreferences(TEST_SEAM_PREFS, MODE_PRIVATE).getString(KEY_FAULT, null) == fault

    private fun requestVpnStart() {
        if (isProxyStopCascadePending() || vpnConsentPending || vpnStartRequested) return
        // The VPN contour is a ByeDPI carrier — starting it over a dead proxy is never
        // what the user means (D-88 UX: «Включите прокси сначала»). In-flight proxy
        // start (Validating/Starting, incl. exit-wait/persist → STARTING) is allowed;
        // a stopping/cascading proxy counts as down. Phase check covers the whole
        // state machine — no flag bookkeeping here.
        when (orchestrator?.uiState?.proxyPhase) {
            ProxyUiPhase.RUNNING, ProxyUiPhase.VALIDATING, ProxyUiPhase.STARTING -> Unit
            else -> {
                findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_requires_proxy)
                return
            }
        }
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
        if (presetValidationPending) return
        val engine = orchestrator ?: return
        engine.requestStart(
            activeArguments.toList(),
            preValidated = engine.uiState.activeArgumentsValidated,
        )
    }

    private fun stopProxy() {
        orchestrator?.requestStop()
    }

    private fun isProxyStopCascadePending(): Boolean =
        getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)
            .getBoolean(KEY_PROXY_STOP_CASCADE_PENDING, false)

    private fun logPresetImport(message: String) {
        if (BuildConfig.DEBUG) Log.i("PresetImport", message)
    }

    /** Explicit Import validates the typed configuration before promoting it to persisted last-good. */
    override fun onResume() {
        super.onResume()
        if (!presetValidationPending) {
            runCatching { orchestrator?.requestStatusQuery() }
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
        orchestrator?.detachListener(orchestratorListener)
        tgController.detachListener(tgControllerListener)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            (backInvokedCallback as? OnBackInvokedCallback)?.let { callback ->
                onBackInvokedDispatcher.unregisterOnBackInvokedCallback(callback)
            }
            backInvokedCallback = null
        }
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

    private companion object {
        const val VPN_CONSENT_REQUEST = 4102
        const val KEY_TG_CONFIG_JSON = "tg_relay_config_json"
        const val TEST_SEAM_PREFS = "byedpi.candidate.test"
        const val KEY_FAULT = "fault"
        const val FAULT_LAST_GOOD_PERSIST = "last-good-persist"
    }
}

