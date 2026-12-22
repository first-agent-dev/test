package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PersistableBundle
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom

/** Thin telemetry-only Diagnostics view. The controller and export actions own the work. */
class DiagnosticsActivity : Activity() {
    private lateinit var controller: DiagnosticsController
    private lateinit var body: TextView
    private var previewJson: String? = null
    private var pendingSaveJson: String? = null
    private var wsrController: RankingRunController? = null
    private var wsrLogText: String? = null

    /** Instrumentation seam for observing the exact clip immediately before system write. */
    internal var clipboardPreWriteObserverForTest: ((ClipData) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = DiagnosticsController(DpiTelemetry.sink(this))
        setContentView(R.layout.activity_diagnostics)
        body = findViewById(R.id.diagnostics_body)
        findViewById<Button>(R.id.diagnostics_preview_button).setOnClickListener {
            previewJson = if (previewJson == null) controller.report().clipboardJson else null
            render()
        }
        findViewById<Button>(R.id.diagnostics_copy_button).setOnClickListener { copyReport() }
        findViewById<Button>(R.id.diagnostics_save_button).setOnClickListener { saveReport() }
        findViewById<Button>(R.id.diagnostics_share_button).setOnClickListener { shareReport() }
        findViewById<Button>(R.id.diagnostics_clear_button).setOnClickListener { confirmClear() }
        setupWsRankingEntry()
        render()
    }

    override fun onDestroy() {
        // WS-R (contract 6): the run does not outlive its owner — kill/destroy settles
        // at Idle with no terminal commit, never a partial snapshot.
        wsrController?.cancel()
        super.onDestroy()
    }

    /** WS-R debug entry (contract 7): hidden entirely outside DEBUG builds (ADR-0001:644). */
    private fun setupWsRankingEntry() {
        val runButton = findViewById<Button>(R.id.diagnostics_wsr_run_button)
        val shareButton = findViewById<Button>(R.id.diagnostics_wsr_share_button)
        val statusView = findViewById<TextView>(R.id.diagnostics_wsr_status)
        if (!BuildConfig.DEBUG) {
            runButton.visibility = View.GONE
            shareButton.visibility = View.GONE
            statusView.visibility = View.GONE
            return
        }
        shareButton.visibility = View.GONE
        runButton.setOnClickListener { onWsrRunTap() }
        shareButton.setOnClickListener { onWsrShareTap() }
    }

    private fun onWsrRunTap() {
        val controller = wsrController
            ?: WsRankingWiring.newController(this) { state -> renderWsrState(state) }.also { wsrController = it }
        when (val start = controller.start()) {
            is RankingStartResult.Busy ->
                findViewById<TextView>(R.id.diagnostics_wsr_status).text =
                    getString(R.string.diagnostics_wsr_busy)
            is RankingStartResult.Accepted -> Unit
        }
    }

    private fun renderWsrState(state: RankingRunState) {
        val statusView = findViewById<TextView>(R.id.diagnostics_wsr_status)
        val shareButton = findViewById<Button>(R.id.diagnostics_wsr_share_button)
        when (state) {
            RankingRunState.Idle -> {
                statusView.text = getString(R.string.diagnostics_wsr_idle)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Running -> {
                statusView.text = getString(R.string.diagnostics_wsr_running)
                shareButton.visibility = View.GONE
            }
            is RankingRunState.Done -> {
                val logFile = File(filesDir, "ws-r/ws-r-run-${state.logSeq}.log")
                wsrLogText = runCatching { logFile.readText(Charsets.UTF_8) }.getOrNull()
                statusView.text = getString(R.string.diagnostics_wsr_done, state.logSeq, state.entryCount)
                shareButton.visibility = if (wsrLogText == null) View.GONE else View.VISIBLE
            }
            is RankingRunState.Failed -> {
                statusView.text = getString(R.string.diagnostics_wsr_failed, state.reason)
                shareButton.visibility = View.GONE
            }
        }
    }

    private fun onWsrShareTap() {
        val text = wsrLogText ?: return
        val logSeq = (wsrController?.state as? RankingRunState.Done)?.logSeq ?: return
        val intent = DiagnosticsExportActions.createPlainShareIntent(
            context = this,
            fileName = "ws-r-run-$logSeq.log",
            text = text,
            clipLabel = "WS-R log",
        ) ?: return
        startActivity(Intent.createChooser(intent, getString(R.string.diagnostics_wsr_share_button)))
    }

    private fun render() {
        val state = controller.state()
        val coverageText = when (state.networkCoverage) {
            DiagnosticsCoverage.ACTIVE -> getString(R.string.diagnostics_coverage_active)
            DiagnosticsCoverage.PENDING -> getString(R.string.diagnostics_coverage_pending)
            DiagnosticsCoverage.LOST -> getString(R.string.diagnostics_coverage_lost)
            DiagnosticsCoverage.UNKNOWN -> getString(R.string.diagnostics_coverage_unknown)
            DiagnosticsCoverage.NOT_RUN -> getString(R.string.diagnostics_coverage_not_run)
        }
        val layerDisclosure = if (state.engineLayerOnly) {
            R.string.diagnostics_engine_layer_only
        } else {
            R.string.diagnostics_full_path_unverified
        }
        val historyDisclosure = when {
            state.evidenceState == EvidenceState.NOT_RUN -> R.string.diagnostics_history_not_run
            state.historyComplete -> R.string.diagnostics_history_complete
            else -> R.string.diagnostics_history_incomplete
        }
        val lines = mutableListOf(
            getString(R.string.diagnostics_state_title, state.evidenceState.name),
            getString(R.string.diagnostics_event_count, state.eventCount),
            getString(R.string.diagnostics_network_coverage, coverageText),
            getString(historyDisclosure),
            getString(if (state.storageDegraded) R.string.diagnostics_storage_degraded else R.string.diagnostics_storage_healthy),
            getString(layerDisclosure),
            getString(R.string.diagnostics_capability_verdict, state.capabilityState),
        )
        previewJson?.let(lines::add)
        body.text = lines.joinToString(separator = "\n")
        body.contentDescription = getString(R.string.diagnostics_body_content_description, state.evidenceState.name.lowercase())
    }

    private fun copyReport() {
        if (!DiagnosticsExportActions.clearReportCache(this)) {
            Toast.makeText(this, R.string.diagnostics_copy_failed, Toast.LENGTH_LONG).show()
            return
        }
        val report = controller.report()
        val copied = DiagnosticsExportActions.copyToClipboard(
            this,
            report.clipboardJson,
            getString(R.string.diagnostics_clip_label),
            beforeSystemWrite = clipboardPreWriteObserverForTest,
        )
        render()
        Toast.makeText(
            this,
            if (copied) R.string.diagnostics_copy_complete else R.string.diagnostics_copy_failed,
            Toast.LENGTH_LONG,
        ).show()
    }

    @Suppress("DEPRECATION")
    private fun saveReport() {
        if (!DiagnosticsExportActions.clearReportCache(this)) {
            Toast.makeText(this, R.string.diagnostics_save_failed, Toast.LENGTH_LONG).show()
            return
        }
        pendingSaveJson = controller.report().fileJson
        render()
        try {
            startActivityForResult(
                DiagnosticsExportActions.createSaveIntent(getString(R.string.diagnostics_export_file_name)),
                REQUEST_CREATE_DOCUMENT,
            )
        } catch (_: ActivityNotFoundException) {
            pendingSaveJson = null
            Toast.makeText(this, R.string.diagnostics_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CREATE_DOCUMENT) return
        val json = pendingSaveJson
        pendingSaveJson = null
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK || json == null) return
        if (!DiagnosticsExportActions.writeSaveResult(contentResolver, uri, json)) {
            Toast.makeText(this, R.string.diagnostics_save_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun shareReport() {
        val report = controller.report()
        val send = DiagnosticsExportActions.createShareIntent(
            this,
            report,
            getString(R.string.diagnostics_clip_label),
        )
        render()
        if (send == null) {
            Toast.makeText(this, R.string.diagnostics_share_failed, Toast.LENGTH_LONG).show()
            return
        }
        try {
            startActivity(Intent.createChooser(send, getString(R.string.diagnostics_share_chooser_title)))
        } catch (_: ActivityNotFoundException) {
            DiagnosticsExportActions.clearReportCache(this)
            Toast.makeText(this, R.string.diagnostics_share_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_clear_title)
            .setMessage(R.string.diagnostics_clear_message)
            .setNegativeButton(R.string.diagnostics_clear_cancel, null)
            .setPositiveButton(R.string.diagnostics_clear_confirm) { _, _ ->
                val journalCleared = controller.clear()
                val cacheCleared = DiagnosticsExportActions.clearReportCache(this)
                previewJson = null
                if (!journalCleared || !cacheCleared) {
                    Toast.makeText(this, R.string.diagnostics_clear_failed, Toast.LENGTH_LONG).show()
                }
                render()
            }
            .show()
    }

    companion object {
        private const val REQUEST_CREATE_DOCUMENT = 6201
    }
}

/** Report orchestration stays outside the Activity; nonce generation is per report. */
internal class DiagnosticsController(
    private val journal: DpiTelemetryJournal,
    private val nonceSource: () -> ByteArray = { ByteArray(16).also(SecureRandom()::nextBytes) },
) {
    fun state(): DiagnosticsUiState = DiagnosticsUiReducer.reduce(
        events = journal.events(),
        health = journal.health(),
        nowMs = System.currentTimeMillis(),
    )

    fun report(): DiagnosticReport {
        journal.flush()
        val nonce = nonceSource()
        require(nonce.size == 16) { "report nonce must be 128-bit" }
        val nonceHex = nonce.joinToString("") { "%02x".format(it.toInt() and 0xff) }
        return DiagnosticReportExporter.build(journal.events(), nonceHex)
    }

    fun clear(): Boolean = journal.clear()
}

/** Android-only egress boundary: SAF Save and cache-only FileProvider Share. */
internal object DiagnosticsExportActions {
    private const val CACHE_DIRECTORY = "diagnostic_reports"
    private val REPORT_NAME = Regex("report-[0-9a-f]{32}\\.json")

    /** Build the exact clip used by Copy, keeping sensitivity metadata on its description. */
    internal fun createClipboardClip(text: String, label: String): ClipData =
        ClipData.newPlainText(label, text).apply {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                description.extras = PersistableBundle().apply {
                    putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
                }
            }
        }

    /** [beforeSystemWrite] observes the exact outgoing clip immediately before the system API. */
    fun copyToClipboard(
        context: Context,
        text: String,
        label: String,
        beforeSystemWrite: ((ClipData) -> Unit)? = null,
    ): Boolean {
        if (text.toByteArray(Charsets.UTF_8).size > DiagnosticReportExporter.MAX_CLIPBOARD_BYTES) return false
        return runCatching {
            val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
            val clip = createClipboardClip(text, label)
            beforeSystemWrite?.invoke(clip)
            clipboard.setPrimaryClip(clip)
        }.isSuccess
    }

    fun createSaveIntent(title: String): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        type = "application/json"
        putExtra(Intent.EXTRA_TITLE, title)
    }

    fun writeSaveResult(resolver: ContentResolver, uri: Uri, json: String): Boolean {
        if (json.toByteArray(Charsets.UTF_8).size > DiagnosticReportExporter.MAX_FILE_BYTES) return false
        return runCatching {
            val output = resolver.openOutputStream(uri, "w") ?: return false
            output.use { it.write(json.toByteArray(Charsets.UTF_8)) }
        }.isSuccess
    }

    fun createShareIntent(context: Context, report: DiagnosticReport, clipLabel: String): Intent? {
        if (!clearReportCache(context)) return null
        if (report.fileJson.toByteArray(Charsets.UTF_8).size > DiagnosticReportExporter.MAX_FILE_BYTES) return null
        if (!report.reportNonceHex.matches(Regex("[0-9a-f]{32}"))) return null
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
        val file = File(directory, "report-${report.reportNonceHex}.json")
        return try {
            FileOutputStream(file).use { output ->
                output.write(report.fileJson.toByteArray(Charsets.UTF_8))
                output.flush()
                output.fd.sync()
            }
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.diagnostics", file)
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) {
                file.delete()
                return null
            }
            Intent(Intent.ACTION_SEND).apply {
                type = "application/json"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, clipLabel, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }

    fun clearReportCache(context: Context): Boolean = runCatching {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.exists()) return true
        if (!directory.isDirectory) return false
        val files = directory.listFiles() ?: return false
        files.filter { REPORT_NAME.matches(it.name) }
            .all { it.isFile && (it.delete() || !it.exists()) }
    }.getOrDefault(false)

    /**
     * WS-R debug-share (contract 8, TEST-WSR-L2-06): the full unredacted run log goes
     * out as a SEPARATE cache file through the same FileProvider mechanism. Q65 report
     * budgets ([DiagnosticReportExporter] caps) are deliberately NOT applied — INV3
     * amendment: the WS-R log is complete and unredacted; storage hygiene lives in the
     * store's bounded sequence, not in redaction here.
     */
    fun createPlainShareIntent(context: Context, fileName: String, text: String, clipLabel: String): Intent? {
        val directory = File(context.cacheDir, CACHE_DIRECTORY)
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) return null
        directory.listFiles()?.filter { it.name.startsWith("ws-r-run-") }?.forEach { it.delete() }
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
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, clipLabel, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } catch (_: Exception) {
            file.delete()
            null
        }
    }
}
