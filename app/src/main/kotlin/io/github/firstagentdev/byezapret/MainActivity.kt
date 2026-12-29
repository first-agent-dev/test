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
import android.widget.Toast
import android.widget.ScrollView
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
    private lateinit var domainSetStore: DomainSetStore
    private var domainSetDraftGroups: List<DomainGroup> = emptyList()
    private var domainSetPrevious: DomainSetSelection? = null
    // CT-I05-6.1: edit-detection baseline for the hostlist field — NOT a display
    // snapshot; written only by the session-field seam (baseline BEFORE setText).
    // I09-2 (CT-I09-2): the strategy line and its preview are no longer shown in the settings,
    // so there is nothing left for this watcher to invalidate — only the hostlist remains.
    private var committedHostlistText = ""
    // List rebuild gate: rows rebuild only when the catalog or the active row changes.
    private var renderedCatalog: List<StrategyPoolEntry>? = null
    private var renderedActiveNumber: Int? = null
    private val vpnStartGate = VpnStartGate()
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
        if (queryId != null) {
            if (queryId != vpnStatusQueryId) return
            renderVpnStatusSnapshot(resultCode, resultData)
            return
        }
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
        // Lifecycle callbacks may feed the explicit stop cascade; status snapshots
        // return above and never replay a lifecycle edge.
        if (isProxyStopCascadePending()) {
            orchestrator?.onVpnCascadeResult(resultCode)
        }
    }

    /** Reconcile local view flags from a read-only snapshot without replaying a cascade edge. */
    private fun renderVpnStatusSnapshot(resultCode: Int, resultData: Bundle?) {
        val phase = when (resultCode) {
            VpnModeService.RESULT_READY -> VpnLifecyclePhase.READY
            VpnModeService.RESULT_STARTING -> VpnLifecyclePhase.STARTING
            VpnModeService.RESULT_STOPPING -> VpnLifecyclePhase.STOPPING
            VpnModeService.RESULT_STOPPED -> VpnLifecyclePhase.STOPPED
            VpnModeService.RESULT_FAILED -> VpnLifecyclePhase.TERMINAL
            else -> return
        }
        val resultRunId = resultData?.getLong(VpnModeService.EXTRA_RUN_ID, 0L) ?: 0L
        if (!shouldApplyVpnCallback(vpnRunId, vpnTerminalObserved, vpnStopRequested, resultRunId, phase)) return
        if (resultRunId > vpnRunId) {
            vpnRunId = resultRunId
            vpnTerminalObserved = false
            vpnStopRequested = false
        }
        val statusResource = when (phase) {
            VpnLifecyclePhase.READY -> R.string.vpn_running.also {
                vpnConsentPending = false
                vpnStartRequested = true
                vpnStopRequested = false
            }
            VpnLifecyclePhase.STARTING -> R.string.vpn_starting.also {
                vpnConsentPending = false
                vpnStartRequested = true
                vpnStopRequested = false
            }
            VpnLifecyclePhase.STOPPING -> R.string.vpn_stopping.also {
                vpnStopRequested = true
                vpnStartRequested = true
            }
            VpnLifecyclePhase.STOPPED -> R.string.vpn_stopped.also {
                vpnTerminalObserved = true
                vpnStopRequested = false
                vpnConsentPending = false
                vpnStartRequested = false
            }
            VpnLifecyclePhase.TERMINAL -> {
                vpnTerminalObserved = true
                vpnStopRequested = false
                vpnConsentPending = false
                vpnStartRequested = false
                findViewById<TextView>(R.id.vpn_status).text = getString(
                    R.string.vpn_failed,
                    resultData?.getString(VpnModeService.EXTRA_ERROR) ?: "Неизвестная ошибка",
                )
                lastRenderedVpnPhase = 0
                return
            }
        }
        findViewById<TextView>(R.id.vpn_status).setText(statusResource)
        lastRenderedVpnPhase = statusResource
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
        // CT-I07-23.8 (INV18.5): launched by the rotation notice's button - the same
        // connectTelegram() the button above calls, reached with one tap from the shade.
        handleOpenConnectExtra(intent)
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
        findViewById<Button>(R.id.diagnostics_open_button).setOnClickListener {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        findViewById<Button>(R.id.back_from_feedback_button).setOnClickListener { showHome() }
        findViewById<Button>(R.id.feedback_history_share_button).setOnClickListener { shareFeedbackHistory() }
        findViewById<EditText>(R.id.domain_set_custom_input).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) {
                updateDomainSetPreview()
                maybeAutosaveDomainSet()
            }
        })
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
        loadOrCreateTgConfig()?.let { initialTgConfig ->
            bindTgSettingsInputs(initialTgConfig)
            tgController.syncWithServiceActive(TgRelayService.isActive, initialTgConfig.port)
        }
        // L7: this is a fresh process, so "isActive" is false for a relay the owner had switched on
        // before the system killed it. Restore only what was on, never what was switched off.
        restoreTgRelayAfterProcessDeath()
        ensureNotificationPermission()
        if (VpnModeService.isActive) {
            vpnStartRequested = true
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_running)
        }
    }

    override fun onRestoreInstanceState(savedInstanceState: Bundle) {
        super.onRestoreInstanceState(savedInstanceState)
        // Q62/F-D: view-state restore fires TextWatchers, so the sticky orchestrator state is
        // authoritative — reset the change-trackers and re-assert the render. I09-2: the settings
        // error view no longer has a watcher of its own, but a restored field can still arrive
        // out of step with it, so the trackers are reset all the same.
        lastRenderedProxyPhase = null
        lastRenderedValidationError = null
        lastRenderedVpnPhase = 0
        orchestrator?.uiState?.let { state ->
            syncVpnFlagsFromState(state)
            renderControllerState(state)
        }
    }

    private fun renderControllerState(state: DpiUiState) {
        // SLICE-I05-6 (CT-I05-6.1): every strategy-bearing view renders from one snapshot.
        val snapshot = strategySnapshot()
        snapshot?.let { renderStrategyViews(it) }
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
        // Task 2026-12-21: the top line is the same two-state engine projection as the
        // notification anchor — «показывать только текущий последний статус». Transient
        // tap claims (Busy/stale/accepted) never render here: they are diagnostics rows.
        val projectionText =
            ContourShadeRenderer.projectionText(this, engineStatusProjection(state, snapshot))
        findViewById<TextView>(R.id.next_action_status).apply {
            if (text.toString() != projectionText) text = projectionText
            if (visibility != View.VISIBLE) visibility = View.VISIBLE
        }
        val error = SettingsErrorText.of(
            validationError = state.validationError,
            attributionUnverified = state.attributionStatus == AttributionStatus.UNVERIFIED,
            proxyError = state.proxyError,
            unverifiedText = getString(R.string.proxy_attribution_unverified),
        )
        // I09-2 (CT-I09-2 / INV12.7): the one error surface of the settings screen. It carries the
        // validation error, the unconfirmed engine configuration and the proxy error — nothing is
        // lost by dropping the separate error view under the removed strategy preview — and it stays empty when all is well,
        // which is what the owner asked for: «все, только эти пункты остаются в рендере».
        if (error != lastRenderedValidationError) {
            findViewById<TextView>(R.id.strategy_pool_status).text = error
            lastRenderedValidationError = error
        }
        if (vpnStartGate.hintOutdated(state.proxyPhase)) {
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_stopped)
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
                // rc17: a refusal is not a failure - the relay is still running, so the phase stays and
                // the owner is told why the request was not applied.
                TgRelayService.RESULT_REFUSED -> tgController.onStartRefused(
                    notice = resultData?.getString(TgRelayService.EXTRA_ERROR) ?: getString(R.string.tg_start_refused),
                    port = port,
                    active = resultData?.getBoolean(TgRelayService.EXTRA_ACTIVE, TgRelayService.isActive)
                        ?: TgRelayService.isActive,
                    activeGeneration = resultData?.getInt(
                        TgRelayService.EXTRA_ACTIVE_GENERATION,
                        tgController.generation,
                    ) ?: tgController.generation,
                    callbackGeneration = gen,
                )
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

    /**
     * rc13 (SSOT): the activity does not build a store any more - it asks the one owner for it. A
     * second constructor is a second place the secret could live, and that is exactly the "double
     * ownership" this release removes. Another schema version stops the load without touching the
     * secret.
     */
    private val tgConfigStore: TgConfigStore by lazy { TgConfigHolder.of(this) }

    /** Null when the schema is unknown, the store cannot be read, or durability is required but absent. */
    private fun loadOrCreateTgConfig(requirePersisted: Boolean = false): TgRelayConfig? {
        val loaded = tgConfigStore.load()
        // D-rc16-2: a failed write is a fact for the log as well - the owner gets the notice, the
        // journal line `config` carries `persisted:false`, and logcat keeps the store's own state.
        if (!loaded.persisted) Log.w("TgConfig", "tg config not persisted: state=${loaded.state} store=${tgConfigStore.storeKind}")
        val notice = tgConfigNotice(loaded)
        if (notice.isNotEmpty()) tgController.onHandoffNotice(notice)
        if (requirePersisted && !loaded.canHandoff) return null
        return loaded.config
    }

    private fun tgConfigNotice(load: TgConfigLoad): String = load.notices.mapNotNull { notice ->
        when (notice) {
            TgConfigNotice.OLD_SCHEMA -> getString(R.string.tg_config_old_schema)
            TgConfigNotice.READ_FAILED -> getString(R.string.tg_config_read_failed)
            TgConfigNotice.SECRET_REGENERATED -> getString(R.string.tg_config_secret_regenerated)
            TgConfigNotice.PERSIST_FAILED -> getString(R.string.tg_config_persist_failed)
            TgConfigNotice.FAKE_TLS_DROPPED -> getString(R.string.tg_config_fake_tls_dropped)
        }
    }.distinct().joinToString("\n")

    private fun startTgRelay() {
        // A config from another schema version is not started: the owner is told, the secret stays.
        val config = loadOrCreateTgConfig() ?: return
        val gen = tgController.beginStart(config.port)
        TgRelayService.start(this, config, tgCallback, gen)
    }

    /**
     * L7 (round-2 review): a killed process takes the relay with it and `START_NOT_STICKY` means nobody
     * brings it back - the 2026-12-27 field journal shows a run that simply stopped existing 27 s in.
     * The service records the owner's intent, so the next open of the app can restore it; the start is
     * issued from a foreground activity, which is the only place Android 12+ allows an FGS to be started.
     */
    private fun restoreTgRelayAfterProcessDeath() {
        if (TgRelayService.isActive || tgController.state.phase == TgUiPhase.STARTING) return
        if (!tgRelayIntentFlag().shouldRestore()) return
        val config = loadOrCreateTgConfig(requirePersisted = true) ?: return
        val gen = tgController.beginStart(config.port)
        TgRelayService.start(this, config, tgCallback, gen)
        tgController.onHandoffNotice(getString(R.string.tg_restored_after_death))
    }

    private fun stopTgRelay() {
        val gen = tgController.beginStop()
        TgRelayService.stop(this, tgCallback, gen)
    }

    /**
     * CT-I07-23.8 (INV18.5): the rotation notice's button is a projection of the connect button -
     * this extra is its only payload, and it runs the very same [connectTelegram] flow.
     */
    private fun handleOpenConnectExtra(source: Intent?) {
        if (source?.getBooleanExtra(TgRelayService.EXTRA_OPEN_CONNECT, false) == true) {
            window.decorView.post { connectTelegram() }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleOpenConnectExtra(intent)
    }

    private fun connectTelegram() {
        // Never hand an ephemeral secret to Telegram: the next process may not reproduce it.
        val config = loadOrCreateTgConfig(requirePersisted = true) ?: return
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
        val current = loadOrCreateTgConfig() ?: return
        val rawDomains = findViewById<EditText>(R.id.tg_cf_domains_input).text?.toString().orEmpty()
        val decodedDomains = TgRelayConfigCodec.decodeUpstreamDomains(rawDomains)
        val h2Enabled = findViewById<android.widget.CheckBox>(R.id.tg_h2_media_checkbox).isChecked
        val validated = TgRelayConfigCodec.validate(
            port = current.port,
            secretHex = current.secretHex,
            h2MediaEnabled = h2Enabled,
            cfDomains = decodedDomains,
        )
        when (validated) {
            is TgConfigValidation.Rejected -> {
                tgController.onHandoffNotice(validated.reason)
            }
            is TgConfigValidation.OldSchema -> {
                // validate() never returns this - but the type is sealed, and an honest branch beats
                // an else that would silently swallow a new state later (CZ-23).
                tgController.onHandoffNotice(getString(R.string.tg_config_old_schema))
            }
            is TgConfigValidation.Accepted -> {
                val updated = validated.config
                when (val saved = TgConfigSave.save(tgConfigStore, updated)) {
                    is TgConfigSave.Saved -> {
                        bindTgSettingsInputs(saved.config)
                        tgController.onHandoffNotice(getString(R.string.tg_settings_saved, saved.config.cfDomains.size))
                        if (TgRelayService.isActive) {
                            val stopGen = tgController.beginStop()
                            TgRelayService.stop(this, tgCallback, stopGen)
                            val startGen = tgController.beginStart(saved.config.port)
                            TgRelayService.start(this, saved.config, tgCallback, startGen)
                        }
                    }
                    is TgConfigSave.PersistFailed -> {
                        // Do not apply or restart with the unsaved value. Keep the last readable
                        // config in the inputs and tell the owner that the write did not land. If
                        // even that read failed, say so rather than presenting null as absence.
                        bindTgSettingsInputs(saved.current ?: current)
                        val notice = if (saved.readFailed) {
                            getString(R.string.tg_config_read_failed)
                        } else {
                            getString(R.string.tg_config_persist_failed)
                        }
                        tgController.onHandoffNotice(notice)
                    }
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
        // Screen transitions re-enter from the top: the single shared ScrollView keeps the
        // previous screen's offset, which otherwise lands Home mid-list with the start
        // button clipped under the top edge (DpiData manualConfirmation click constraint).
        findViewById<ScrollView>(R.id.root_scroll).scrollTo(0, 0)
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

    private fun renderStrategyPool(s: StrategySnapshot) {
        val container = findViewById<LinearLayout>(R.id.settings_strategy_list)
        container.removeAllViews()
        s.rows.forEach { row ->
            row.opensMethod?.let { container.addView(methodHeading(it)) }
            val view = TextView(this)
            view.text = row.anchor
            view.maxLines = 1
            view.ellipsize = TextUtils.TruncateAt.END
            view.textSize = 14f
            view.setPadding(0, 12, 0, 12)
            if (row.number == s.activeNumber) {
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
    }

    /** CT-I07-2.6: names the bypass method above its group of strategies. */
    private fun methodHeading(method: StrategyMethod): TextView = TextView(this).apply {
        setText(
            when (method) {
                StrategyMethod.OWN -> R.string.strategy_method_own
                StrategyMethod.OOB_AND_RECORD -> R.string.strategy_method_oob_and_record
                StrategyMethod.HEADER_AND_RECORD -> R.string.strategy_method_header_and_record
                StrategyMethod.VERSION_AND_RECORD -> R.string.strategy_method_version_and_record
                StrategyMethod.SPLIT -> R.string.strategy_method_split
                StrategyMethod.FAKE -> R.string.strategy_method_fake
                StrategyMethod.FAKE_AND_RECORD -> R.string.strategy_method_fake_and_record
                StrategyMethod.DISORDER_AND_RECORD -> R.string.strategy_method_disorder_and_record
                StrategyMethod.OOB_IN_NAME -> R.string.strategy_method_oob_in_name
                StrategyMethod.COMBINED -> R.string.strategy_method_combined
            },
        )
        isAccessibilityHeading = true
        textSize = 13f
        alpha = 0.7f
        setPadding(0, 28, 0, 4)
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
        // Tap → entry-идентичность строки, а не индекс в каталоге.
        val session = StrategyPoolUi.stateForTapRow(
            StrategyPoolUi.rowsFrom(userListStore.load()),
            index,
            hostlist,
        )
        if (session == null) {
            Log.w("StrategyPool", "pool tap ignored: row $index out of range")
            return
        }
        applyPoolSession(statusView, session)
    }

    /**
     * First-run seed (UX contract, user 2026-12-14) by IDENTITY: the first CATALOG entry.
     */
    private fun seedFirstRunStrategy() {
        val seed = StrategyPoolUi.firstRunSeedEntry(userListStore.load()) ?: return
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
        applyPoolSession(statusView, SessionState(seed.sourceLine, hostlist))
    }

    private fun applyPoolSession(statusView: TextView, session: SessionState) {
        when (
            val materialized = SessionStateStore.materialize(session, ByedpiEngineClient.neutralDefaultArguments())
        ) {
            is SessionMaterializeResult.Invalid -> statusView.text = materialized.reason
            is SessionMaterializeResult.Materialized -> {
                // Q67 owner routing (review finding): the row tap is a SELECTION — the
                // switch owner applies it transactionally while running, or stages it
                // while stopped. Nothing persists here; last-good commits on READY only.
                val admitted = orchestrator?.selectStrategy(
                    SwitchTarget(
                        arguments = materialized.argv,
                        label = materialized.label,
                        state = materialized.state,
                    ),
                    warning = materialized.preset.warnings.joinToString("\n"),
                ) ?: false
                if (!admitted) {
                    statusView.text = "Выбор не применён: ByeDPI занят или выполняет переход"
                    return
                }
                statusView.text = ""
            }
        }
    }

    private fun showFeedback() {
        findViewById<View>(R.id.home_panel).visibility = View.GONE
        findViewById<View>(R.id.feedback_panel).visibility = View.VISIBLE
        strategySnapshot()?.let { renderFeedback(it) }
    }

    private fun renderFeedback(s: StrategySnapshot) {
        val label = s.label.takeIf { candidate -> candidate.isNotBlank() }
            ?: s.line
            ?: getString(R.string.feedback_no_active)
        findViewById<TextView>(R.id.feedback_strategy_label).text = label
        val container = findViewById<LinearLayout>(R.id.feedback_rows_container)
        container.removeAllViews()
        if (s.runId <= 0L || s.line == null) return
        val selection = domainSelection()
        val rows = selection.groups.filter { group -> group.enabled }
            .map { group -> group.id to group.name }
            .toMutableList()
        if (selection.customDomains.isNotEmpty()) {
            rows += "custom" to getString(R.string.feedback_custom_group)
        }
        val votes = feedbackStore().votesForStrategy(strategyHashOf(s.line))
        rows.forEach { (groupId, groupName) ->
            container.addView(feedbackRowView(groupId, groupName, votes[groupId], s))
        }
    }

    private fun feedbackRowView(group: String, label: String, vote: FeedbackVote?, s: StrategySnapshot): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val labelView = TextView(this).apply {
            text = label
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val up = Button(this).apply {
            text = "👍"
            alpha = if (vote == FeedbackVote.CONFIRMED) 1f else 0.45f
            setOnClickListener { toggleFeedback(group, FeedbackVote.CONFIRMED, s) }
        }
        val down = Button(this).apply {
            text = "👎"
            alpha = if (vote == FeedbackVote.REJECTED) 1f else 0.45f
            setOnClickListener { toggleFeedback(group, FeedbackVote.REJECTED, s) }
        }
        row.addView(labelView)
        row.addView(up)
        row.addView(down)
        return row
    }

    private fun toggleFeedback(group: String, vote: FeedbackVote, s: StrategySnapshot) {
        val line = s.line ?: return
        val state = orchestrator?.uiState ?: return
        val stable = stableAttributionFromUi(state)
        val renderedConfig = voteConfigToken(s.entryId ?: STRATEGY_ID_CUSTOM, strategyHashOf(line))
        if (VoteGuard.decide(
                VoteGuardInput(
                    renderedRunId = s.runId,
                    renderedConfigToken = renderedConfig,
                    stableAttribution = stable,
                    attributionStatus = state.attributionStatus,
                    expectedGapOpen = state.expectedGapOpen,
                    pendingTransition = state.pendingTransition,
                ),
            ) !is VoteGuardDecision.Accept
        ) return
        val record = feedbackRecordFor(
            sessionRunId = s.runId,
            timestamp = System.currentTimeMillis(),
            strategyLine = line,
            entryId = s.entryId,
            group = group,
            vote = vote,
            networkType = currentNetworkType(this),
            activeDomainSetHash = StrategyScope.effectiveHash(
                domainSelection().activeDomainSetHash,
                line,
            ),
            engineRevision = ByedpiEngineClient.REVISION,
        )
        if (!saveVote(record, line)) {
            Toast.makeText(this, "Не удалось сохранить голос", Toast.LENGTH_SHORT).show()
        }
        renderFeedback(s)
    }

    private fun shareFeedbackHistory() {
        val text = feedbackHistory().text()
        val intent = text?.let {
            DiagnosticsExportActions.createPlainShareIntent(
                context = this,
                fileName = FeedbackHistoryLog.SHARE_FILE_NAME,
                text = it,
                clipLabel = getString(R.string.feedback_history_share),
            )
        }
        if (intent == null) {
            val message = if (text == null) R.string.feedback_history_empty else R.string.feedback_history_share_failed
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            return
        }
        startActivity(Intent.createChooser(intent, getString(R.string.feedback_history_share)))
    }

    private fun feedbackStore() = DpiFeedbackStore(
        SharedPrefsFeedbackPersistence(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)),
    )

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
        strategySnapshot()?.let { renderStrategyViews(it) }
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
            row.opensMethod?.let { container.addView(methodHeading(it)) }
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
        val result = SettingsMergeUi.addFromClipboard(strategyEditorState.entries, text)
        if (result.added > 0) {
            strategyEditorState = SettingsMergeUi.EditorState(result.entries)
            if (!persistStrategyEditor()) return
        }
        val summary = getString(R.string.strategy_import_result, result.added, result.known, result.rejected.size)
        findViewById<TextView>(R.id.strategy_editor_status).text =
            (listOf(summary) + result.rejected.map { getString(R.string.strategy_import_rejected, it.number, it.message) })
                .joinToString("\n")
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

    private fun persistStrategyEditor(): Boolean {
        if (!userListStore.save(strategyEditorState.entries)) {
            findViewById<TextView>(R.id.strategy_editor_status).text = "Не удалось сохранить список стратегий"
            return false
        }
        findViewById<TextView>(R.id.strategy_editor_status).text = ""
        renderStrategyEditor()
        return true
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
        // CT-I05-6.2 (bug C2): compose-preset re-derived from the CURRENT session — a
        // cached ByeDpiPreset went stale after shade-promote and rewrote the line back.
        val sessionState = when (val read = SharedSessionStateWriter(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)).read()) {
            is SessionLoadResult.Valid -> read.state
            else -> null
        }
        // CT-I07-4.1 (INV9.11, D1): no session yet on a fresh install — compose from the staged
        // selection, or the first catalog line, instead of refusing to save the domains.
        val fallbackLine = orchestrator?.uiState?.activeStrategy?.line
            ?: userListStore.load().firstOrNull()?.sourceLine
        // CT-I07-16.10 (INV9.13, CZ-10): compose over the owner's live line (staged or running),
        // not the persisted session — a stale last-good line would cancel the staged choice.
        val preset = presetForSession(sessionState, fallbackLine, liveLine = orchestrator?.liveStrategyLine)
        if (preset == null) {
            findViewById<TextView>(R.id.settings_domain_status).text =
                "Сначала выберите стратегию в списке"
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
                        val hostlist = configuration.hostlist
                        val activeLabel = configuration.summary()
                        // Q67 owner routing (review finding): a domain update is a
                        // SELECTION of the recomposed configuration — applied through the
                        // switch owner (transactional while running, staged while stopped).
                        // Never write SessionState behind the owner's back: that clobbers
                        // a staged selection or repersists a stale confirmed line.
                        val admitted = orchestrator?.selectStrategy(
                            SwitchTarget(
                                arguments = arguments,
                                label = activeLabel,
                                state = SessionState(preset.sourceLine, hostlist.domains),
                            ),
                        ) ?: false
                        // CT-I07-16.9 (INV9.13, CZ-05): persist only after admission. A Busy owner
                        // leaves the saved file and the autosave diff base exactly as they were.
                        if (!DomainSaveAdmission.persist(admitted)) {
                            status.text = "Домены не сохранены: конфигурация не применена, ByeDPI занят"
                            return@post
                        }
                        if (domainSetStore.save(draft) !is DomainSetSaveResult.Saved) {
                            status.text = "Не удалось сохранить список доменов"
                            return@post
                        }
                        // F1: база для computeDiff/автосейва = реально сохранённое состояние.
                        domainSetPrevious = draft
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
                    // First-run seed (UX contract, user 2026-12-14): «first-run works
                    // immediately» — a clean install selects the first catalog strategy
                    // through the very same tap flow (persist + setPreset + render).
                    // По идентичности: первая каталожная запись.
                    seedFirstRunStrategy()
                    return
                }
            }
        }
        when (val materialized = SessionStateStore.materialize(session, ByedpiEngineClient.neutralDefaultArguments())) {
            is SessionMaterializeResult.Invalid -> invalidateLoadedSession(materialized.reason)
            is SessionMaterializeResult.Materialized -> {
                orchestrator?.setPreset(
                    ActiveStrategy(
                        line = materialized.state.strategyLine,
                        label = materialized.label,
                        arguments = materialized.argv,
                    ),
                    validated = true,
                )
                renderStrategyViews(
                    committedSnapshot(
                        line = materialized.state.strategyLine,
                        hostlistText = materialized.state.hostlistDomains.joinToString("\n"),
                        label = materialized.label,
                        arguments = materialized.argv,
                    ),
                )
            }
        }
    }

    /**
     * SLICE-I05-6 (CT-I05-6.1): the ONE snapshot every strategy view renders from —
     * run truth from the orchestrator DTO, hostlist from one atomic session read,
     * catalog from the shared user list (same CONFIG_PREFS the ladder steps over).
     * Host-local assembly is mirrored in VpnModeService.strategySnapshot (review F5) —
     * keep the input list in sync when adding a snapshot field.
     */
    private fun strategySnapshot(): StrategySnapshot? {
        val state = orchestrator?.uiState ?: return null
        // Q67 projection SSOT + feedback #2 (F-I): assembled through the shared
        // [StrategySnapshot.fromUiState] seam — the same inputs the shade renders from.
        val hostlistFallback = when (
            val read = SharedSessionStateWriter(getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE)).read()
        ) {
            is SessionLoadResult.Valid -> read.state.hostlistDomains.joinToString("\n")
            else -> ""
        }
        return StrategySnapshot.fromUiState(state, hostlistFallback, userListStore.load())
    }

    /** Commit-time snapshot: identity from the just-committed values, runId from SSOT. */
    private fun committedSnapshot(
        line: String?,
        hostlistText: String,
        label: String,
        arguments: List<String>,
    ): StrategySnapshot = StrategySnapshot.capture(
        line = line,
        hostlistText = hostlistText,
        label = label,
        arguments = arguments,
        runId = orchestrator?.uiState?.activeRunId ?: 0L,
        catalog = userListStore.load(),
    )

    /**
     * The single render seam (CT-I05-6.1/6.2): session fields, list, status and the
     * feedback panel all derive from [s]. Tick-render rules (anti-clobber): the read-only
     * line field always syncs; the hostlist field and preview label only move while the
     * user has no unsaved hostlist edit (input == committed baseline) or the commit came
     * from that very input; baselines are written BEFORE setText so the watcher never
     * flags programmatic writes.
     */
    private fun renderStrategyViews(s: StrategySnapshot) {
        writeSessionFields(s)
        if (settingsScreen == SettingsMergeUi.Screen.Settings) {
            if (s.catalog != renderedCatalog || s.activeNumber != renderedActiveNumber) {
                renderStrategyPool(s)
                renderedCatalog = s.catalog
                renderedActiveNumber = s.activeNumber
            }
        }
        if (findViewById<View>(R.id.feedback_panel).visibility == View.VISIBLE) {
            renderFeedback(s)
        }
    }

    private fun writeSessionFields(s: StrategySnapshot) {
        // I09-2 (CT-I09-2): the strategy line and its flag breakdown are no longer shown on the
        // settings screen — the applied strategy stands once, in next_action_status. Only the
        // hostlist field is still synced with the session here.
        val hostlistInput = findViewById<EditText>(R.id.hostlist_input)
        val fieldHostlist = hostlistInput.text.toString()
        val unsaved = fieldHostlist != committedHostlistText
        // An unsaved edit is left alone, unless this very input is what was committed (tap
        // persisted it) — the field may hold the raw typed form (case/IDN), and it is this
        // commit's source exactly when it canonicalizes to the committed text.
        if (!unsaved || fieldHostlist == s.hostlistText || canonicalHostlistText(fieldHostlist) == s.hostlistText) {
            committedHostlistText = s.hostlistText
            if (fieldHostlist != s.hostlistText) {
                hostlistInput.setText(s.hostlistText)
            }
        }
    }

    /** Canonical form of raw hostlist input; unparseable input maps to itself (never adopts). */
    private fun canonicalHostlistText(raw: String): String =
        (ByedpiHostlist.parse(raw) as? HostlistResult.Accepted)
            ?.hostlist?.domains?.joinToString("\n") ?: raw

    private fun invalidateLoadedSession(reason: String) {
        val neutral = ByedpiEngineClient.neutralDefaultArguments()
        orchestrator?.setPreset(
            ActiveStrategy(
                line = null,
                label = getString(R.string.active_strategy_default),
                arguments = neutral,
            ),
            validated = false,
            warning = reason,
        )
        // I09-2 (CT-I09-2): the same reason reaches the owner through the preset warning above,
        // which is state.validationError, which is the one error surface of the settings screen.
        renderStrategyViews(
            committedSnapshot(
                line = null,
                hostlistText = "",
                label = getString(R.string.active_strategy_default),
                arguments = neutral,
            ),
        )
    }

    private fun requestVpnStart() {
        if (isProxyStopCascadePending() || vpnConsentPending || vpnStartRequested) return
        // D-88: a stopping proxy counts as down, a starting one as up.
        if (!vpnStartGate.admit(orchestrator?.uiState?.proxyPhase)) {
            findViewById<TextView>(R.id.vpn_status).setText(R.string.vpn_requires_proxy)
            return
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
        // allNetworks is deprecated (API 31, racy snapshot advisory); the synchronous
        // any-network VPN probe cannot use the callback API without changing semantics.
        @Suppress("DEPRECATION")
        val allNetworks = connectivity.allNetworks
        return allNetworks.any { network ->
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
        if (presetValidationPending) {
            Log.w("ByedpiEngineStart", "UI start ignored: preset validation pending")
            return
        }
        val engine = orchestrator ?: return
        val arguments = engine.uiState.activeStrategy.arguments
        val admitted = engine.requestStart(
            arguments,
            preValidated = engine.uiState.activeArgumentsValidated,
        )
        if (!admitted) {
            Log.w("ByedpiEngineStart", "UI start not admitted by orchestrator")
            return
        }
        // The engine is already starting: the notice only informs and never blocks it.
        if (EmptySelectionNotice.isNeeded(arguments)) {
            AlertDialog.Builder(this)
                .setMessage(R.string.empty_selection_notice)
                .setPositiveButton(R.string.empty_selection_ok, null)
                .show()
        }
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
    }
}

