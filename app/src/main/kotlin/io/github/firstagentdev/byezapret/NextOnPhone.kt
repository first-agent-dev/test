package io.github.firstagentdev.byezapret

import android.content.Context
import android.content.Intent
import java.io.File

internal fun Context.liveTraffic() = LiveTraffic(File(noBackupFilesDir, LiveTraffic.FILE))

/** The services the user has chosen; the standard ones until he has. */
internal fun Context.domainSelection(): DomainSetSelection =
    (DomainSetStore(FileDomainSetPersistence(File(filesDir, "domain-sets.json"))).load() as? DomainSetRead.Valid)?.selection
        ?: DomainSetStore.selectionOf(DomainSetDefaults.groups())

/** What "Next" knows at this moment, for the services chosen now. */
internal fun Context.nextFacts(selection: DomainSetSelection = domainSelection()): NextFacts {
    val services = selection.groups.filter { it.enabled }.map { it.id } + ServiceHosts.CUSTOM
    val live = liveTraffic().read()
    return NextFacts(
        votes = DpiFeedbackStore(SharedPrefsFeedbackPersistence(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE))).records(),
        network = currentNetworkType(this),
        nowMs = System.currentTimeMillis(),
        checks = strategyChecks().read().checks.filter { it.service in services },
        live = LiveReport(live.troubles.filter { it.service in services }, live.results.filter { it.service in services }),
    )
}

internal fun Context.serviceName(id: String): String =
    DomainSetDefaults.groups().firstOrNull { it.id == id }?.name ?: if (id == ServiceHosts.CUSTOM) getString(R.string.diagnostics_custom_domains) else id

/** `:engine` has said something: its line, and whether the services work, for whoever draws the shade in the app's process. */
internal fun Context.depositEngine(intent: Intent) {
    val line = intent.getStringExtra(ContourShadeSync.EXTRA_LINE).takeIf { !intent.getBooleanExtra(ContourShadeSync.EXTRA_GONE, false) }
    val proposal = if (line == null) null else (applicationContext as ByeZapretApplication).proposal()
    ContourShadeState.depositEngine(line, proposal?.let(::proposalText))
}

private fun Context.proposalText(proposal: Proposal): String {
    val advice = when {
        proposal.strategy != null -> R.string.proposal_next
        proposal.checked -> R.string.proposal_nothing_found
        else -> R.string.proposal_not_checked
    }
    return "${troubleText(proposal.trouble)} ${getString(advice)}"
}

internal fun Context.troubleText(trouble: LiveResult): String =
    getString(R.string.proposal_trouble, serviceName(trouble.service), trouble.failed, trouble.tried)
