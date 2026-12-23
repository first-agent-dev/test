package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

/** What happened to the connections of the selected services (CT-I07-1.7), and the WS-R runs. */
class DiagnosticsActivity : Activity() {
    private lateinit var body: TextView
    private var wsrEntry: WsRankingEntryUi? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_diagnostics)
        body = findViewById(R.id.diagnostics_body)
        findViewById<Button>(R.id.diagnostics_share_button).setOnClickListener { shareJournal() }
        findViewById<Button>(R.id.diagnostics_clear_button).setOnClickListener { confirmClear() }
        wsrEntry = WsRankingEntryUi(this).also { it.attach(savedInstanceState) }
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        wsrEntry?.saveState(outState)
    }

    override fun onDestroy() {
        // WS-R (contract 6): the run does not outlive its owner — kill/destroy settles
        // at Idle with no terminal commit, never a partial snapshot.
        wsrEntry?.cancel()
        super.onDestroy()
    }

    private fun refresh() = aside(
        work = {
            val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(1)
            val lines = ConnectionJournal.read(connectionJournalDirectory())
            val lost = ConnectionSummary.lost(lines, since)
            describe(ConnectionSummary.of(lines, since)) +
                if (lost > 0) "\n\n" + getString(R.string.diagnostics_lost, lost) else ""
        },
        show = { body.text = it },
    )

    private fun describe(services: List<ServiceSummary>): String {
        if (services.isEmpty()) return getString(R.string.diagnostics_connections_empty)
        val names = DomainSetDefaults.groups().associate { it.id to it.name } +
            (ServiceHosts.CUSTOM to getString(R.string.diagnostics_custom_domains))
        return services.joinToString("\n\n") { service ->
            (listOf(names[service.service] ?: service.service) + service.paths.flatMap(::describe)).joinToString("\n")
        }
    }

    private fun describe(path: PathSummary): List<String> {
        val network = when (path.net) {
            "wifi" -> getString(R.string.diagnostics_network_wifi)
            "cellular" -> getString(R.string.diagnostics_network_cellular)
            else -> getString(R.string.diagnostics_network_other)
        }
        return listOf(getString(R.string.diagnostics_path, network, path.strategy, path.ok, path.rated)) +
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
        Outcome.DNS.wire -> getString(R.string.diagnostics_dns)
        else -> failure
    }

    private fun shareJournal() = aside(
        work = {
            val lines = ConnectionJournal.read(connectionJournalDirectory())
            val text = lines.joinToString("\n", postfix = "\n")
            lines.isEmpty() to if (lines.isEmpty()) null else DiagnosticsExportActions.createPlainShareIntent(
                this, ConnectionJournal.SHARE_FILE_NAME, text, getString(R.string.diagnostics_share_button),
            )
        },
        show = { (empty, intent) ->
            when {
                empty -> toast(R.string.diagnostics_connections_empty)
                intent == null -> toast(R.string.diagnostics_share_failed)
                else -> startActivity(Intent.createChooser(intent, getString(R.string.diagnostics_share_button)))
            }
        },
    )

    private fun confirmClear() {
        AlertDialog.Builder(this)
            .setTitle(R.string.diagnostics_clear_title)
            .setMessage(R.string.diagnostics_clear_message)
            .setNegativeButton(R.string.diagnostics_clear_cancel, null)
            .setPositiveButton(R.string.diagnostics_clear_confirm) { _, _ ->
                if (!ConnectionJournal.clear(connectionJournalDirectory())) toast(R.string.diagnostics_clear_failed)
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
}

/** The only way files leave the app: a copy in the cache, handed over through FileProvider. */
internal object DiagnosticsExportActions {
    private const val CACHE_DIRECTORY = "diagnostic_reports"

    /**
     * Vote history, connection journal and the WS-R log (contract 8, TEST-WSR-L2-06): complete and
     * unredacted, because the user shares them himself. Their size is bounded where they are written.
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
