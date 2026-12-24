package io.github.firstagentdev.byezapret

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import android.widget.Button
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
    private lateinit var body: TextView
    private lateinit var checkButton: Button
    private lateinit var checkBody: TextView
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
        findViewById<Button>(R.id.diagnostics_share_button).setOnClickListener { shareJournal() }
        findViewById<Button>(R.id.diagnostics_clear_button).setOnClickListener { confirmClear() }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        refreshCheck()
    }

    override fun onPause() {
        checkBody.removeCallbacks(everySecond)
        super.onPause()
    }

    private fun startOrStopCheck() {
        if (checkGoes) {
            LabService.stop(this)
        } else {
            val selection = (DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json"))).load() as? DomainSetRead.Valid)?.selection
            if (selection?.groups.orEmpty().none { it.enabled }) return toast(R.string.lab_nothing_selected)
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
            // CT-I09-1 (INV11): what pressing the button will do, and how long it takes. Owner,
            // 2026-12-24: «перед запуском проверка писала бы, что именно она сейчас сделает и сколько это займёт».
            val disclosure = LabDisclosure.of(own.size, selection?.groups.orEmpty().filter { it.enabled }.map { it.name })
            CheckView(report.status, CheckedService.of(report.checks, own), disclosure)
        },
        show = { (status, services, disclosure) ->
            val now = System.currentTimeMillis()
            val starting = status.let { it == null || it.updated < startedAt } && now - startedAt < START_MS
            checkGoes = starting || status?.isGoing(now) == true
            checkButton.setText(if (checkGoes) R.string.lab_stop else R.string.lab_start)
            val head = when {
                starting -> getString(R.string.lab_starting)
                status == null -> null
                else -> describe(status, now)
            }
            checkBody.text = (LabCheckBody.of(checkGoes, head, disclosure) + services.map(::describe)).joinToString("\n\n")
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
    private data class CheckView(val status: CheckStatus?, val services: List<CheckedService>, val disclosure: String)

    private fun describe(status: CheckStatus, now: Long): String = when (status.state) {
        CheckState.RUNNING -> status.progress.let { progress ->
            when {
                !status.isGoing(now) -> getString(R.string.lab_interrupted)
                progress == null -> getString(R.string.lab_starting)
                progress.confirming -> getString(R.string.lab_confirming, serviceName(progress.service))
                else -> getString(R.string.lab_progress, serviceName(progress.service), progress.done, progress.total)
            }
        }
        CheckState.DONE -> getString(R.string.lab_done)
        CheckState.NO_ANSWER -> getString(R.string.lab_no_answer)
        CheckState.NO_CONTROL -> getString(R.string.lab_no_control)
        CheckState.NETWORK -> getString(R.string.lab_network)
        CheckState.TIME -> getString(R.string.lab_time)
        CheckState.STOPPED -> getString(R.string.lab_stopped)
        CheckState.OTHER_VPN -> getString(R.string.lab_other_vpn)
    }

    private fun describe(checked: CheckedService): String {
        fun list(strategies: List<Pair<Int, Long>>) = strategies.joinToString { (number, ms) -> getString(R.string.lab_strategy, number, ms) }
        val time = Date(checked.time).let { "${DateFormat.getDateFormat(this).format(it)} ${DateFormat.getTimeFormat(this).format(it)}" }
        return listOfNotNull(
            getString(R.string.lab_service, serviceName(checked.service), networkName(checked.network), time),
            getString(R.string.lab_nothing).takeIf { checked.works.isEmpty() && checked.passed.isEmpty() },
            checked.works.takeIf { it.isNotEmpty() }?.let { getString(R.string.lab_works, list(it)) },
            checked.passed.takeIf { it.isNotEmpty() }?.let { getString(R.string.lab_passed, list(it)) },
            checked.fails.takeIf { it > 0 }?.let { getString(R.string.lab_fails, it) },
            checked.unclear.takeIf { it > 0 && it < checked.fails + checked.works.size + checked.passed.size + it }?.let { getString(R.string.lab_unclear, it) },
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
        Outcome.DNS.wire -> getString(R.string.diagnostics_dns)
        else -> failure
    }

    private fun shareJournal() = aside(
        work = {
            val lines = ConnectionJournal.read(connectionJournalDirectory()) + ConnectionJournal.read(labJournalDirectory())
            val text = (lines + sharedChecks()).joinToString("\n", postfix = "\n")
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
                val cleared = listOf(connectionJournalDirectory(), labJournalDirectory()).map(ConnectionJournal::clear)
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
