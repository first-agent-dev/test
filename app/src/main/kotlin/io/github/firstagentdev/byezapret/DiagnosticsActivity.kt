package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.net.Uri
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.Date
import java.util.concurrent.TimeUnit
import org.json.JSONObject

/** The check of all strategies (CT-I07-3.2) and what happened to the connections of the selected services (CT-I07-1.7). */
class DiagnosticsActivity : Activity() {
    /**
     * H3 (rc2..rc10 review): the flag was written from the probe thread and read from the UI thread.
     * Two fast taps on a device with relaxed memory ordering could start two probes at once; the gate
     * is now atomic, so "one probe at a time" is a property and not a hope.
     */
    private val netCheckRunning = java.util.concurrent.atomic.AtomicBoolean(false)

    private lateinit var body: TextView
    private lateinit var checkButton: Button
    private lateinit var checkBody: TextView
    private lateinit var settingsWindowLimit: EditText
    private lateinit var settingsWindow: EditText
    private lateinit var settingsCooldown: EditText
    private lateinit var settingsFastStreak: EditText
    private lateinit var settingsFastThreshold: EditText
    private lateinit var settingsAnswer: EditText
    private lateinit var settingsPairAttempts: EditText
    private lateinit var settingsDialAttempts: EditText
    private lateinit var extendedLogging: android.widget.CheckBox
    private lateinit var settingsStatus: TextView

    /** What the owner had in the fields when the screen opened; unrelated typing is never overwritten. */
    // CT-I07-16.4 (INV13.11, CZ-02): the draft tracker is the pure SettingsDraft — the Activity
    // lifecycle (show/resume/save) only feeds it field snapshots.
    private val settingsDraft = SettingsDraft()

    private val everySecond = Runnable { refreshCheck() }

    /** The process of the check needs a moment before it writes its first line. */
    private var startedAt = 0L
    private var checkGoes = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diagnostics)
        body = findViewById(R.id.diagnostics_body)
        checkButton = findViewById<Button>(R.id.diagnostics_check_button).also { it.setOnClickListener { startOrStopCheck() } }
        checkBody = findViewById(R.id.diagnostics_check_body)
        findViewById<Button>(R.id.diagnostics_report_button).setOnClickListener { showReport() }
        findViewById<Button>(R.id.diagnostics_report_share_button).setOnClickListener { shareReport() }
        settingsWindowLimit = findViewById(R.id.diagnostics_settings_window_limit)
        settingsWindow = findViewById(R.id.diagnostics_settings_window)
        settingsCooldown = findViewById(R.id.diagnostics_settings_cooldown)
        settingsFastStreak = findViewById(R.id.diagnostics_settings_fast_streak)
        settingsFastThreshold = findViewById(R.id.diagnostics_settings_fast_threshold)
        settingsAnswer = findViewById(R.id.diagnostics_settings_answer)
        settingsPairAttempts = findViewById(R.id.diagnostics_settings_pair_attempts)
        settingsDialAttempts = findViewById(R.id.diagnostics_settings_dial_attempts)
        settingsStatus = findViewById(R.id.diagnostics_settings_status)
        findViewById<Button>(R.id.diagnostics_settings_save).setOnClickListener { saveSettings() }
        extendedLogging = findViewById(R.id.diagnostics_extended_logging)
        extendedLogging.isChecked = getSharedPreferences(TgDiagnosticsSettings.PREFS, MODE_PRIVATE)
            .getBoolean(TgDiagnosticsSettings.KEY_EXTENDED_LOGGING, false)
        extendedLogging.setOnCheckedChangeListener { _, checked ->
            getSharedPreferences(TgDiagnosticsSettings.PREFS, MODE_PRIVATE)
                .edit()
                .putBoolean(TgDiagnosticsSettings.KEY_EXTENDED_LOGGING, checked)
                .apply()
        }
        showSettings()
        findViewById<Button>(R.id.diagnostics_netcheck_button).setOnClickListener { runNetCheck() }
        findViewById<Button>(R.id.diagnostics_share_button).setOnClickListener { pickJournal() }
        findViewById<Button>(R.id.diagnostics_clear_button).setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        refreshCheck()
        // CT-I07-14.1/16.4 (INV13.11, F1/CZ-02): reload only while untouched - any unsaved edit survives the resume.
        if (settingsDraft.untouched(settingsText())) showSettings()
    }

    override fun onPause() {
        checkBody.removeCallbacks(everySecond)
        super.onPause()
    }

    /**
     * The lab pacing and patience (2026-12-25): six numbers, seconds in tenths so "1,5" and "1.5"
     * are the same. Saved to a file atomically; the :lab process reads it at the start of the next
     * check, so saving never disturbs a check already running.
     */
    private fun showSettings() {
        val settings = LabSettingsStore(File(filesDir, LabSettingsStore.FILE)).load()
        settingsWindowLimit.setText(settings.windowLimit.toString())
        settingsWindow.setText(LabSettings.tenthsText((settings.windowMs / 100L).toInt()))
        settingsCooldown.setText(LabSettings.tenthsText((settings.cooldownMs / 100L).toInt()))
        settingsFastStreak.setText(settings.fastStreak.toString())
        settingsFastThreshold.setText(settings.fastThresholdMs.toString())
        settingsAnswer.setText(LabSettings.tenthsText(settings.answerMs / 100))
        settingsPairAttempts.setText(settings.pairAttempts.toString())
        settingsDialAttempts.setText(settings.dialAttempts.toString())
        settingsDraft.show(settingsText())
    }

    private fun settingsText(): List<String> = listOf(
        settingsWindowLimit, settingsWindow, settingsCooldown,
        settingsFastStreak, settingsFastThreshold, settingsAnswer, settingsPairAttempts, settingsDialAttempts,
    ).map { it.text.toString() }

    private fun saveSettings() {
        val settings = LabSettings.fromTenths(
            windowLimit = settingsWindowLimit.text.toString().trim().toIntOrNull() ?: -1,
            windowTenths = LabSettings.parseTenths(settingsWindow.text.toString()) ?: -1,
            cooldownTenths = LabSettings.parseTenths(settingsCooldown.text.toString()) ?: -1,
            fastStreak = settingsFastStreak.text.toString().trim().toIntOrNull() ?: -1,
            fastThresholdMs = settingsFastThreshold.text.toString().trim().toIntOrNull() ?: -1,
            answerTenths = LabSettings.parseTenths(settingsAnswer.text.toString()) ?: -1,
            pairAttempts = settingsPairAttempts.text.toString().trim().toIntOrNull() ?: -1,
            dialAttempts = settingsDialAttempts.text.toString().trim().toIntOrNull() ?: -1,
        )
        if (settings == null) {
            settingsStatus.setText(R.string.lab_settings_wrong)
            Toast.makeText(this, R.string.lab_settings_wrong, Toast.LENGTH_LONG).show()
            return
        }
        if (LabSettingsStore(File(filesDir, LabSettingsStore.FILE)).save(settings)) {
            settingsDraft.show(settingsText())
            settingsStatus.setText(R.string.lab_settings_applies_next)
            Toast.makeText(this, R.string.lab_settings_applies_next, Toast.LENGTH_LONG).show()
        } else {
            settingsStatus.setText(R.string.lab_settings_failed)
            Toast.makeText(this, R.string.lab_settings_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun startOrStopCheck() {
        if (checkGoes) {
            LabService.stop(this)
        } else {
            val selection = (DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json"))).load() as? DomainSetRead.Valid)?.selection
            if (selection?.groups.orEmpty().none { it.enabled }) return toast(R.string.lab_nothing_selected)
            // E509: незачем запускать прогон, которому нечего проверять, и незачем винить потом сеть.
            val own = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE))).load()
            if (checkable(own) == 0) return toast(if (own.isEmpty()) R.string.lab_nothing_in_list else R.string.lab_nothing_fits)
            startedAt = System.currentTimeMillis()
            LabService.start(this)
        }
        refreshCheck()
    }

    private fun refreshCheck(): Unit = aside(
        work = {
            val prefs = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            val report = strategyChecks().read()
            val own = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load()
            val selection = (DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json"))).load() as? DomainSetRead.Valid)?.selection
            // CT-I07-16.2 (INV13.14, CZ-15): services measured in this run keep their headline honest.
            val measuredFrom = report.status?.let { report.starts[it.network]?.time ?: 0L } ?: 0L
            val measured = measuredFrom > 0 && report.checks.any { it.network == report.status?.network && it.time >= measuredFrom }
            // CT-I09-1 (INV11): what pressing the button will do, and how long it takes. Owner,
            // 2026-12-24: «перед запуском проверка писала бы, что именно она сейчас сделает и сколько это займёт».
            val disclosure = LabDisclosure.of(own.size, selection?.groups.orEmpty().filter { it.enabled }.map { it.name }, checkable(own))
            val allServices = CheckedService.of(report.checks, own)
            // CT-I07-8.1 (INV13.10): same filter as the report — only the status network is shown.
            val shownServices = if (report.status == null) allServices else allServices.filter { it.network == report.status.network }
            CheckView(
                report.status,
                shownServices,
                LabReport.otherNetworksNote(allServices, report.status?.network),
                disclosure,
                own.withIndex().associate { (at, entry) -> entry.id to at + 1 },
                report.starts[report.status?.network]?.time,
                measured,
            )
        },
        show = { view ->
            val status = view.status
            val now = System.currentTimeMillis()
            val starting = status.let { it == null || it.updated < startedAt } && now - startedAt < START_MS
            checkGoes = starting || status?.isGoing(now) == true
            checkButton.setText(if (checkGoes) R.string.lab_stop else R.string.lab_start)
            // CT-I09-2: пока проверка идёт, видно, что она делает прямо сейчас, а не только «5 из 26».
            val head = if (starting) listOf(LabStatus.STARTING) else LabStatus.of(status, view.startedAt, now, view.numbers, measured = view.measured)
            // CT-I07-5.3 (INV13.9): вывод по группам над списком сервисов — те же строки, что в отчёте.
            // CT-I07-18.1 (INV13.9, CZ-13-A): same coverage rule as the report — the screen's run start.
            val conclusion = LabReport.conclusion(view.services, status?.network, status?.state, view.startedAt ?: 0L).joinToString("\n").ifEmpty { null }
            // CT-I07-19.1 (INV13.15, CZ-16): the same previous-run pointer the report carries.
            val previousNote = LabReport.previousRunNote(view.services, status?.state, view.startedAt ?: 0L)
            checkBody.text = (LabCheckBody.of(checkGoes, head.joinToString("\n").ifEmpty { null }, view.disclosure) + listOfNotNull(conclusion, previousNote) + view.services.map(::describe) + listOfNotNull(view.otherNetworks))
                .joinToString("\n\n")
            checkBody.removeCallbacks(everySecond)
            if (checkGoes) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                checkBody.postDelayed(everySecond, 1_000)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        },
    )

    /** One read of everything the check block needs, so the page is drawn from a single moment. */
    private data class CheckView(
        val status: CheckStatus?,
        val services: List<CheckedService>,
        val otherNetworks: String?,
        val disclosure: String,
        val numbers: Map<String, Int>,
        val startedAt: Long?,
        val measured: Boolean,
    )

    private fun describe(checked: CheckedService): String {
        fun list(strategies: List<Pair<Int, Long>>) = strategies.joinToString { (number, ms) -> getString(R.string.lab_strategy, number, ms) }
        val time = Date(checked.time).let { "${DateFormat.getDateFormat(this).format(it)} ${DateFormat.getTimeFormat(this).format(it)}" }
        return listOfNotNull(
            getString(R.string.lab_service, serviceName(checked.service), networkName(checked.network), time),
            // INV11.14 и INV13.7: «ни одна не прошла» говорим, только когда их правда пробовали. Пустой
            // результат — это «проверить не удалось», и к стратегиям он отношения не имеет.
            getString(if (checked.fails > 0) R.string.lab_nothing else R.string.lab_not_checked)
                .takeIf { checked.works.isEmpty() && checked.passed.isEmpty() && !checked.directOk },
            getString(R.string.lab_direct_ok).takeIf { checked.directOk },
            checked.works.takeIf { it.isNotEmpty() }?.let { getString(R.string.lab_works, list(it)) },
            checked.passed.takeIf { it.isNotEmpty() }?.let { getString(R.string.lab_passed, list(it)) },
            checked.fails.takeIf { it > 0 }?.let { getString(R.string.lab_fails, it) },
            checked.unclear.takeIf { it > 0 && !checked.directOk }?.let { getString(R.string.lab_unclear, it) },
        ).joinToString("\n")
    }

    private fun networkName(net: String): String = when (net) {
        "wifi" -> getString(R.string.diagnostics_network_wifi)
        "cellular" -> getString(R.string.diagnostics_network_cellular)
        else -> getString(R.string.diagnostics_network_other)
    }

    private fun refresh() = aside(
        work = {
            val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            val lines = ConnectionJournal.read(connectionJournalDirectory())
            val lost = ConnectionSummary.lost(lines, since)
            // INV12.7: one number for the list, the shade and this page — the id stays the identity.
            val numbers = StrategyPoolUi.rowsFrom(
                UserStrategyListStore(SharedPrefsUserStrategyListPersistence(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE))).load(),
            ).associate { it.entry.id to it.number }
            describe(ConnectionSummary.of(lines, since) { id -> numbers[id] }) +
                if (lost > 0) "\n\n" + getString(R.string.diagnostics_lost, lost) else ""
        },
        show = { body.text = it },
    )

    private fun describe(services: List<ServiceSummary>): String {
        if (services.isEmpty()) return getString(R.string.diagnostics_connections_empty)
        return services.joinToString("\n\n") { service ->
            (listOf(serviceName(service.service)) + service.paths.flatMap(::describe)).joinToString("\n")
        }
    }

    /**
     * CT-I07-15.2 (INV15.2) + R-3: the TG contour's own block; empty says so under its heading.
     *
     * Four lines an agent can act on: how much was rejected and how much of everything that is, why,
     * what the live sessions looked like, and how long the setup took. Everything else (percentiles,
     * bursts, per-stage tables) is derivable from the journal file and is not computed here.
     */
    private fun describeTg(summary: TgJournalSummary): String {
        if (summary.isEmpty) return getString(R.string.diagnostics_tg_empty)
        val byStage = summary.attemptsByStage
        val reasons = summary.rejectedByReason
        val share = String.format(java.util.Locale.ROOT, "%.1f%%", summary.rejectedShare * 100.0)
        val transport = summary.transportMix.entries
            .sortedByDescending { it.value }
            .joinToString(", ") { "${it.key.name} ${it.value}" }
            .ifEmpty { "—" }
        val closed = summary.closeCauses.entries
            .sortedByDescending { it.value }
            .joinToString(", ") { "${it.key.name} ${it.value}" }
        return listOfNotNull(
            getString(R.string.diagnostics_tg_sessions, summary.sessions, summary.rejected, share),
            getString(
                R.string.diagnostics_tg_reasons,
                TgRejectReason.entries
                    .filter { (reasons[it] ?: 0) > 0 }
                    .joinToString(", ") { reason -> "${reason.name} ${reasons[reason]}" },
            ).takeIf { reasons.isNotEmpty() },
            getString(R.string.diagnostics_tg_live, summary.sessions, summary.mediaDcSessions, transport)
                .takeIf { summary.sessions > 0 },
            getString(R.string.diagnostics_tg_closed, closed).takeIf { closed.isNotEmpty() },
            getString(R.string.diagnostics_tg_bytes, summary.up, summary.down)
                .takeIf { summary.up > 0 || summary.down > 0 },
            getString(
                R.string.diagnostics_tg_attempts,
                byStage[TgAttemptStage.DNS] ?: 0,
                byStage[TgAttemptStage.TCP] ?: 0,
                byStage[TgAttemptStage.TLS] ?: 0,
                byStage[TgAttemptStage.UPGRADE] ?: 0,
            ).takeIf { byStage.isNotEmpty() },
            getString(
                R.string.diagnostics_tg_setup,
                summary.setupMaxMs,
                TgJournalSummary.SETUP_BUDGET_MS / 1000,
                summary.setupOverBudget,
            ).takeIf { summary.setupMaxMs > 0 },
        ).joinToString("\n")
    }

    private fun describe(path: PathSummary): List<String> {
        return listOf(getString(R.string.diagnostics_path, networkName(path.net), path.label, path.ok, path.rated)) +
            path.failures.map { (failure, count) -> getString(R.string.diagnostics_failure, describe(failure), count) } +
            path.network.map { (failure, count) -> getString(R.string.diagnostics_network_failure, describe(failure), count) } +
            listOfNotNull(path.unrated.takeIf { it > 0 }?.let { getString(R.string.diagnostics_unrated, it) })
    }

    private fun describe(failure: String): String = when (failure) {
        ConnectionSummary.STALLED -> getString(R.string.diagnostics_stalled)
        Outcome.HELLO_LOST.wire -> getString(R.string.diagnostics_hello_lost)
        Outcome.SILENT.wire -> getString(R.string.diagnostics_silent)
        Outcome.NO_REPLY.wire -> getString(R.string.diagnostics_no_reply)
        Outcome.RESET.wire -> getString(R.string.diagnostics_reset)
        Outcome.ALERT.wire -> getString(R.string.diagnostics_alert)
        Outcome.NOT_TLS.wire -> getString(R.string.diagnostics_not_tls)
        Outcome.NO_TCP.wire -> getString(R.string.diagnostics_no_tcp)
        Outcome.ENGINE_REFUSED.wire -> getString(R.string.diagnostics_engine_refused)
        Outcome.DNS.wire -> getString(R.string.diagnostics_dns)
        else -> failure
    }

    /** CT-I09-3 (INV11): отчёт о проверке можно посмотреть здесь же и отправить файлом. */
    /**
     * CZ-33: probes the CF `/api` edge from the app itself (TLS and plain, POST and HEAD) and writes the
     * result into the TG journal, so the owner can send the answer along with the journal and needs
     * neither a PC nor root - Termius cannot read another app's logcat on Android 4.1+ anyway.
     */
    private fun runNetCheck() {
        if (!netCheckRunning.compareAndSet(false, true)) return
        val raw = getSharedPreferences(CONFIG_PREFS, MODE_PRIVATE).getString(TG_CONFIG_JSON_KEY, null)
        val domains = runCatching {
            val array = org.json.JSONObject(raw ?: "").optJSONArray("cfDomains")
            (0 until (array?.length() ?: 0)).mapNotNull { array?.optString(it)?.takeIf(String::isNotBlank) }
        }.getOrDefault(emptyList())
        if (domains.isEmpty()) {
            // The gate was taken before the config was read: give it back, or one empty config would
            // wedge the button for the rest of the process's life.
            netCheckRunning.set(false)
            android.app.AlertDialog.Builder(this)
                .setTitle(getString(R.string.diagnostics_netcheck_title))
                .setMessage(getString(R.string.diagnostics_netcheck_no_domain))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        Thread {
            val report = ArrayList<String>()
            // One journal instance for the whole probe: two writers on one file is how a prune and an
            // append can cross (H2).
            val journal = runCatching { TgJournal(applicationContext.tgJournalDirectory()) }.getOrNull()
            domains.take(3).forEachIndexed { index, domain ->
                val results = TgNetProbe().probe(domain)
                // F1: the line carries the probe's position and a fingerprint, never the domain - the
                // journal leaves the device through a share sheet (INV3).
                runCatching { journal?.recordNetCheck(index, domain, TgNetProbe.probesJson(results)) }
                report.add(domain + "\n" + results.joinToString("\n") { it.describe() })
            }
            netCheckRunning.set(false)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                android.app.AlertDialog.Builder(this)
                    .setTitle(getString(R.string.diagnostics_netcheck_title))
                    .setMessage(report.joinToString("\n\n"))
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun showReport() = aside(
        work = ::reportText,
        show = { text ->
            when {
                text == null -> toast(R.string.lab_report_empty)
                else -> AlertDialog.Builder(this)
                    .setTitle(R.string.lab_report_show)
                    .setMessage(text)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        },
    )

    private fun shareReport() = aside(
        work = {
            val text = reportText()
            text to text?.let {
                DiagnosticsExportActions.createPlainShareIntent(this, LabReport.SHARE_FILE_NAME, it, getString(R.string.lab_report_share))
            }
        },
        show = { (text, intent) ->
            when {
                text == null -> toast(R.string.lab_report_empty)
                intent == null -> toast(R.string.diagnostics_share_failed)
                else -> startActivity(Intent.createChooser(intent, getString(R.string.lab_report_share)))
            }
        },
    )

    /** Сколько строк списка движок действительно примет: остальные проверка молча пропустит. */
    private fun checkable(entries: List<StrategyPoolEntry>): Int = entries.count { Lab.engineLine(it.sourceLine) != null }

    private fun reportText(): String? {
        val report = strategyChecks().read()
        val own = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE))).load()
        // CT-I07-12.1c (INV14.3, B16/P15): the report needs the recent tail, not the whole journal -
        // memory of this screen stays bounded however long the journal grows.
        return LabReport.of(report, own, ConnectionJournal.readTail(labJournalDirectory(), REPORT_TAIL_BYTES), System.currentTimeMillis())
    }

    /** CT-I07-15.3 (INV15.3): the contour is the owner's choice; the files stay separate. */
    private fun pickJournal() {
        val choices = arrayOf(
            getString(R.string.diagnostics_share_dpi),
            getString(R.string.diagnostics_share_tg),
            getString(R.string.diagnostics_share_both),
        )
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_share_pick)
            .setItems(choices) { _, which -> shareJournal(JournalSharePlan.Pick.entries[which]) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun shareJournal(pick: JournalSharePlan.Pick) = aside(
        work = {
            val dpiLines = ConnectionJournal.read(connectionJournalDirectory()) + ConnectionJournal.read(labJournalDirectory())
            val dpiText = if (dpiLines.isEmpty()) "" else (dpiLines + sharedChecks()).joinToString("\n", postfix = "\n")
            val tgText = TgJournal.read(tgJournalDirectory()).joinToString("\n", postfix = "\n")
            val files = JournalSharePlan.plan(dpiText, tgText, pick)
            val intent = when (files.size) {
                0 -> null
                1 -> DiagnosticsExportActions.createPlainShareIntent(
                    this, files[0].first, files[0].second, getString(R.string.diagnostics_share_button),
                )
                else -> DiagnosticsExportActions.createMultiShareIntent(
                    this, files, getString(R.string.diagnostics_share_button),
                )
            }
            files to intent
        },
        show = { (files, intent) ->
            when {
                files.isEmpty() -> toast(
                    when (pick) {
                        JournalSharePlan.Pick.DPI -> R.string.diagnostics_connections_empty
                        JournalSharePlan.Pick.TG -> R.string.diagnostics_tg_empty
                        JournalSharePlan.Pick.BOTH -> R.string.diagnostics_journals_empty
                    },
                )
                intent == null -> toast(R.string.diagnostics_share_failed)
                else -> startActivity(Intent.createChooser(intent, getString(R.string.diagnostics_share_button)))
            }
        },
    )

    /** Whoever reads the file needs the verdicts and the lines behind the strategy ids. */
    private fun sharedChecks(): List<String> {
        val prefs = getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val strategies = JSONObject()
        UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load().forEach { strategies.put(it.id, it.sourceLine) }
        return listOf(JSONObject().put("strategies", strategies).toString()) +
            listOfNotNull(strategyChecks().raw(), liveTraffic().raw()) +
            // Why the shade said what it said (owner, 2026-12-24): without this line a silent shade
            // could not be explained from the log he shares.
            proposalTrace(prefs)
    }

    private fun proposalTrace(prefs: android.content.SharedPreferences): String {
        val active = (SharedSessionStateWriter(prefs).read() as? SessionLoadResult.Valid)?.state?.strategyLine
        val entries = UserStrategyListStore(SharedPrefsUserStrategyListPersistence(prefs)).load()
        val trace = Proposal.trace(active, entries, nextFacts())
        return JSONObject()
            .put(
                "proposal",
                JSONObject()
                    .put("net", trace.network)
                    .put("activeLine", trace.activeLine)
                    .put("troubles", trace.troubles)
                    .put("troublesHere", trace.troublesHere)
                    .put("services", org.json.JSONArray(trace.services))
                    .put("troubleLines", org.json.JSONArray(trace.troubleLines))
                    .put("service", trace.service)
                    .put("proposed", trace.proposed)
                    .put("checked", trace.checked)
                    .put("shown", trace.shown)
                    .put("why", trace.why),
            )
            .toString()
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_clear_title)
            .setMessage(R.string.diagnostics_clear_message)
            .setNegativeButton(R.string.diagnostics_clear_cancel, null)
            .setPositiveButton(R.string.diagnostics_clear_confirm) { _, _ ->
                val cleared = listOf(ConnectionJournal.clear(connectionJournalDirectory()), ConnectionJournal.clear(labJournalDirectory()), TgJournal.clear(tgJournalDirectory()))
                if (false in cleared) toast(R.string.diagnostics_clear_failed)
                refresh()
            }
            .show()
    }

    /** The journal can hold 10 MB of lines: read it off the main thread. */
    private fun <T> aside(work: () -> T, show: (T) -> Unit) {
        Thread {
            val result = work()
            runOnUiThread { if (!isDestroyed) show(result) }
        }.start()
    }

    private fun toast(message: Int) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private companion object {
        const val START_MS = 10_000L
        const val REPORT_TAIL_BYTES = 2L * 1024 * 1024
    }
}

/** The only way files leave the app: a copy in the cache, handed over through FileProvider. */
internal object DiagnosticsExportActions {
    private const val CACHE_DIRECTORY = "diagnostic_reports"

    /**
     * Vote history and connection journal (contract 8): complete and unredacted, because the user
     * shares them himself. Their size is bounded where they are written.
     */
    fun createPlainShareIntent(context: Context, fileName: String, text: String, clipLabel: String): Intent? {
        val uri = writeShareFile(context, fileName, text) ?: return null
        return Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, clipLabel, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** CT-I07-15.3 (INV15.3): both contours at once, still as separate files. */
    fun createMultiShareIntent(context: Context, files: List<Pair<String, String>>, clipLabel: String): Intent? {
        val uris = files.map { (name, text) -> writeShareFile(context, name, text) ?: return null }
        return Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "text/plain"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newUri(context.contentResolver, clipLabel, uris.first())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    private fun writeShareFile(context: Context, fileName: String, text: String): Uri? {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
        val file = File(directory, fileName)
        return try {
            FileOutputStream(file).use { output ->
                output.write(text.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                file.delete()
                return null
            }
            uri
        } catch (_: Exception) {
            file.delete()
            null
        }
    }
}
