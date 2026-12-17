package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.security.SecureRandom

/** Thin telemetry-only diagnostics surface. Clear never touches plans, votes or lifecycle state. */
class DiagnosticsActivity : Activity() {
    private lateinit var journal: DpiTelemetryJournal
    private lateinit var body: TextView
    private var preview = false
    private var pendingSaveJson: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        journal = DpiTelemetry.sink(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(24, 24, 24, 24) }
        body = TextView(this)
        root.addView(TextView(this).apply {
            text = "Отчёт по allowlist: без исходных строк, адресов и текста ошибок. Копирование помещает диагностические данные в буфер обмена."
        })
        root.addView(body)
        root.addView(button("Предпросмотр / скрыть отчёт") { preview = !preview; render() })
        root.addView(button("Копировать отчёт") { copyReport() })
        root.addView(button("Сохранить отчёт") { saveReport() })
        root.addView(button("Поделиться отчётом") { shareReport() })
        root.addView(button("Очистить диагностику") { confirmClear() })
        setContentView(ScrollView(this).apply { addView(root) })
        render()
    }

    private fun button(label: String, action: () -> Unit): Button = Button(this).apply {
        text = label
        setOnClickListener { action() }
    }

    private fun report(): DiagnosticReport {
        // F4 (CT-I06-1.7) prompt export flush: the durable snapshot is current before
        // the report is built (JVM covers flush(); this is the android caller edge).
        journal.flush()
        val nonce = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
        return DiagnosticReportExporter.build(journal.events(), nonce)
    }

    private fun render() {
        val state = DiagnosticsUiReducer.reduce(journal.events(), journal.health(), System.currentTimeMillis())
        body.text = buildString {
            appendLine("Диагностика DPI — evidence ${state.evidenceState}")
            state.summaryLines.forEach(::appendLine)
            appendLine("История: ${if (state.historyComplete) "полная" else "неполная"}")
            appendLine("Деградация хранилища: ${state.storageDegraded}")
            appendLine("Capability verdict: ${state.capabilityState}")
            if (preview) append(report().clipboardJson)
        }
        body.contentDescription = "dpi_diagnostics_state_${state.evidenceState.name.lowercase()}"
    }

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle("Очистить диагностику?")
            .setMessage("Будут удалены только локальная телеметрия и кэш отчётов. Стратегии, голоса и состояние Proxy/VPN не изменятся.")
            .setNegativeButton("Отмена", null)
            .setPositiveButton("Очистить") { _, _ ->
                val durableClear = journal.clear()
                clearReportCache()
                if (!durableClear) {
                    Toast.makeText(this, R.string.diagnostics_clear_failed, Toast.LENGTH_LONG).show()
                }
                preview = false
                render()
            }
            .show()
    }

    private fun copyReport() {
        val report = report()
        getSystemService(ClipboardManager::class.java).setPrimaryClip(
            ClipData.newPlainText("DPI diagnostics", report.clipboardJson),
        )
    }

    /** Save only through SAF; no direct public-storage paths. */
    @Suppress("DEPRECATION")
    private fun saveReport() {
        val report = report()
        pendingSaveJson = report.fileJson
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "dpi-diagnostics.json")
            },
            REQUEST_CREATE_DOCUMENT,
        )
    }

    @Deprecated("SAF result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CREATE_DOCUMENT) return
        val json = pendingSaveJson
        pendingSaveJson = null
        val uri: Uri = data?.data ?: return
        if (resultCode != RESULT_OK || json == null) return
        runCatching { contentResolver.openOutputStream(uri, "w")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(json) } }
    }

    private fun reportCacheDir(): File = File(cacheDir, "diagnostic_reports").apply { mkdirs() }

    private fun clearReportCache() {
        reportCacheDir().listFiles()?.forEach { file ->
            if (file.isFile && file.name.matches(Regex("report-[0-9a-f]{32}\\.json"))) file.delete()
        }
    }

    /** Share a private cache file via a transient-grant read-only content URI. */
    private fun shareReport() {
        val report = report()
        val dir = reportCacheDir()
        dir.listFiles()?.filter { it.isFile && it.name.matches(Regex("report-[0-9a-f]{32}\\.json")) }
            ?.sortedByDescending(File::lastModified)
            ?.drop(3)
            ?.forEach(File::delete)
        val file = File(dir, "report-${report.reportNonceHex}.json")
        file.writeText(report.fileJson, Charsets.UTF_8)
        val uri = Uri.Builder()
            .scheme("content")
            .authority("$packageName.diagnostics.provider")
            .appendPath(file.name)
            .build()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/json"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(contentResolver, "DPI diagnostics", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(send, "Поделиться отчётом"))
    }

    companion object {
        private const val REQUEST_CREATE_DOCUMENT = 6201
    }
}
