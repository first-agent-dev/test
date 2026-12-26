package io.github.firstagentdev.byezapret

/**
 * One whole check as the `:lab` process does it: [CheckRun] over [LabEngine], every step written down
 * in [StrategyChecks] for the app to show. Without Android, so the bench runs the same code.
 */
internal class Lab(
    /** In the order of "Next": the most promising come first. */
    private val strategies: List<StrategyPoolEntry>,
    private val services: List<CheckService>,
    private val engine: LabEngine,
    private val checks: StrategyChecks,
    private val network: String,
    /** Another answer than at the start: the phone has moved to another network. */
    private val networkId: () -> String,
    private val control: () -> Probe,
    /** Pacing of this check's own requests; defaults are the owner's diagnostics settings. */
    private val settings: LabSettings = LabSettings.DEFAULTS,
) {
    private val lines = strategies.associateWith { engineLine(it.sourceLine) }
    private var progress: CheckProgress? = null
    private var trying: String? = null
    private var skipped = emptyList<String>()
    private var ended = false

    fun run(): CheckState {
        // Runs that died one after another: each of them adds its line, a run that ends clears the list.
        skipped = checks.read().status?.takeIf { it.state == CheckState.RUNNING }?.let { it.skipped + listOfNotNull(it.trying) }.orEmpty()
        checks.begin(status(CheckState.RUNNING))
        val clock = { System.nanoTime() / 1_000_000 }
        val state = CheckRun(
            strategies = strategies.filter { lines[it] != null && it.id !in skipped },
            services = services,
            attempt = { strategy, service, host -> tried(strategy) { engine.attempt(strategy.id, lines.getValue(strategy)!!, service, host) } },
            find = { strategy, service ->
                tried(strategy) {
                    engine.fetch(strategy.id, lines.getValue(strategy)!!, service, CheckService.FINDER, "/report_mapping?di=no")
                }?.let(CheckTargets::videoNames).orEmpty()
            },
            control = control,
            direct = { host -> engine.directAnswer(host) },
            network = networkId,
            clock = clock,
            sleep = {
                Thread.sleep(it)
                show() // waiting is not dying
            },
            stopped = { ended },
            onProgress = {
                progress = it
                show()
            },
            onResults = { service, results, directOk -> checks.write(status(CheckState.RUNNING), service, results, directOk) },
            gate = AttemptGate(settings, clock),
            pairAttempts = settings.pairAttempts,
        ).run()
        end(state)
        return state
    }

    /** From any thread. The first end is the one that is written down. */
    @Synchronized
    fun end(state: CheckState = CheckState.STOPPED) {
        if (ended) return
        ended = true
        trying = null
        checks.write(status(state), force = true)
    }

    private fun <T> tried(strategy: StrategyPoolEntry, request: () -> T): T {
        trying = strategy.id
        show()
        return request().also { trying = null }
    }

    @Synchronized
    private fun show() {
        if (!ended) checks.write(status(CheckState.RUNNING))
    }

    private fun status(state: CheckState) = CheckStatus(network, state, System.currentTimeMillis(), progress, trying, skipped)

    companion object {
        /** Null: the engine cannot take this line. */
        fun engineLine(source: String): List<String>? {
            val preset = (ByedpiCliImporter.parse(source) as? ImportResult.Accepted)?.preset ?: return null
            return EngineDefaults.lineOf(preset.toNativeArgv() + EnginePorts.NEUTRAL_LINE).takeIf { it.fits }?.arguments
        }
    }
}
