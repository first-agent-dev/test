package io.github.firstagentdev.byezapret

import kotlin.random.Random

/** One service to check. [targets]: everything it needs, the most important first; each is a list of names that stand for the same thing. */
internal data class CheckService(val id: String, val targets: List<List<String>>) {
    companion object {
        /** Tells anyone who asks which video servers are near him. */
        const val FINDER = "redirector.googlevideo.com"
    }
}

/** What a finished check says about one strategy and one service. [rank] orders "Next". */
internal enum class Verdict(val wire: String, val rank: Int) {
    /** Two of three rounds at every target. */
    WORKS("works", 3),
    /** Passed the selection and was not checked again: there are five better ones. */
    PASSED("passed", 2),
    /** We know nothing: no control, no address, or nothing at all came through. */
    UNCLEAR("unclear", 1),
    /** Another strategy came through at the same name afterwards, this one did not. */
    FAILS("fails", 0),
}

/** [ms]: time to the first answer at the slowest target. */
internal data class CheckResult(val strategy: StrategyPoolEntry, val service: String, val verdict: Verdict, val ms: Long?)

/** What one control point learned (CT-I07-20.2, INV11.22, A1-1): proven alive by an exact answer, or not proven. */
internal enum class Probe { ONLINE, INCONCLUSIVE }

internal enum class CheckState(val wire: String) {
    RUNNING("running"), DONE("done"), NO_CONTROL("no-control"), NETWORK("network"), TIME("time"), STOPPED("stopped"),
    /** The VPN of another app is on: everything would go through it and "work". */
    OTHER_VPN("other-vpn"),
    /**
     * The run reached its end and every answer was "nothing came through": it has found out nothing.
     * Saying "done" here made the owner reinstall a perfectly good app (his log of 2026-12-24).
     */
    NO_ANSWER("no-answer"),

    /**
     * CT-I07-5.2 (INV11.19): no target stayed alive — every name was removed by DNS/NO_TCP, so the
     * addresses themselves did not answer. Told apart from [NO_ANSWER], where targets answered but
     * nobody came through. Neither is a verdict on the strategies.
     */
    NO_ADDRESS("no-address"),

    /**
     * Nothing was asked at all: the engine takes none of the lines in the list, or no selected service
     * gave a name to ask. The owner read "ни один сервер не ответил" here and took it for a broken
     * network (his log of 2026-12-25) — INV10 forbids stating a guess as a fact, and INV13.7 forbids
     * "ни одна не помогла" where none was tried.
     */
    NOTHING_TO_CHECK("nothing-to-check"),

    /** The run died of its own accord, not by the user's hand: saying "остановлена" would blame him. */
    BROKEN("broken"),

    /**
     * CT-I07-11.1 (INV11.22, B7/P11): legacy — kept so statuses stored before 2026-12-26 still
     * read. Since CT-I07-20.2 (A1-1) the control produces no new GOOGLE_SILENT: "Google did not
     * answer" is INCONCLUSIVE like every other unproven network.
     */
    GOOGLE_SILENT("google-silent"),

    /**
     * CT-I07-20.2 (INV11.22, A1-1): no control endpoint gave an exact answer and the run had
     * measured nothing yet. The control cannot prove the network is dead — endpoints may be
     * filtered, TLS intercepted — so it says exactly that, and nothing about the strategies.
     */
    INCONCLUSIVE("inconclusive"),
}

/**
 * [done] of [total] strategies of [service] are through the selection; [confirming]: the best ones are being
 * checked again. [name] is the host being asked right now and [outcome] what came of the last attempt there,
 * in the words of [Outcome]. [answered] counts the strategies that have come through so far. [noTcp] counts how
 * often in a row the name did not answer at all.
 *
 * INV11.11: [noTcp] is an observation about the name, never a verdict on it. Nothing here may switch a server off.
 */
internal data class CheckProgress(
    val service: String,
    val done: Int,
    val total: Int,
    val confirming: Boolean,
    val name: String? = null,
    val outcome: String? = null,
    val answered: Int = 0,
    val noTcp: Int = 0,
)

/**
 * CT-I07-3.2 and 3.5 (INV11): goes through the list by itself. Services one after another; for each one
 * the selection (one attempt per strategy, the next target only for those that passed the previous live one; a target whose names all died filters nobody (INV11.18)
 * and two more rounds for the five best. A control site is asked before and after every service:
 * without it the results of that service are thrown away.
 */
internal class CheckRun(
    private val strategies: List<StrategyPoolEntry>,
    private val services: List<CheckService>,
    /** Null: the engine did not start. That is not a verdict on the strategy at this site. */
    private val attempt: (strategy: StrategyPoolEntry, service: String, host: String) -> Attempt?,
    /** Names for a target without any, asked at [CheckService.FINDER] through this strategy. Empty: no answer. */
    private val find: (strategy: StrategyPoolEntry, service: String) -> List<String>,
    private val control: () -> Probe,
    /** CT-I07-21.1 (INV11.27, A1-2): direct reachability of a service's primary name, no bypass. */
    private val direct: (String) -> Boolean = { false },
    private val network: () -> String,
    private val clock: () -> Long,
    private val sleep: (Long) -> Unit,
    private val stopped: () -> Boolean = { false },
    private val onProgress: (CheckProgress) -> Unit = {},
    private val onResults: (service: String, results: List<CheckResult>, directOk: Boolean) -> Unit,
    private val random: Random = Random.Default,
    /** CT-I07-13.2 (INV11.23, B14): asks of one name+strategy pair before moving on, 1..3. */
    private val pairAttempts: Int = LabSettings.DEFAULTS.pairAttempts,
    /** Pacing of our own requests (window + cooldown), shared across the runs of one check. */
    private val gate: AttemptGate = AttemptGate(LabSettings.DEFAULTS, clock),
) {
    private class Interrupted(val state: CheckState) : Exception()

    /**
     * What the selection knows. Only DNS drops a name for everybody (INV11.15, B4); NO_TCP and an
     * engine refusal just move the current strategy on (INV11.20). [answered]: somebody elicited a
     * response that is none of DNS / NO_TCP / ENGINE_REFUSED at this target.
     */
    private class Target(
        val names: MutableList<String>,
        /** CT-I07-10.1 (INV11.21, B8/P7): names came from FINDER, so they may be re-asked once. */
        val discovered: Boolean,
    ) {
        val passed = LinkedHashMap<StrategyPoolEntry, MutableList<Long>>()
        val failed = LinkedHashSet<StrategyPoolEntry>()
        var answered = false
        var refreshed = false
    }

    private val home = network()
    private val startedAt = clock()

    // What the run is doing this very moment, for the screen (CT-I09-2). Nothing here decides a verdict.
    private var asking: String? = null
    private var lastOutcome: String? = null
    private var noTcpInARow = 0

    /** CT-I07-5.2/7.2 (INV11.19): whether any target of any service answered somebody in this run. */
    private var sawAnswer = false

    fun run(): CheckState = try {
        // Before anything is asked: with nothing to ask, the silence of the network is not the news (E509).
        if (strategies.isEmpty() || services.isEmpty()) throw Interrupted(CheckState.NOTHING_TO_CHECK)
        controlPoint(learned = false)
        var learned = false
        for (service in services) {
            // CT-I07-21.1 (INV11.27, A1-2): the direct baseline first — the same ClientHello as a
            // treated attempt, over a direct socket, at the primary name only. An answer makes
            // the funnel unnecessary (owner's decision, 2026-12-26): the service is recorded
            // with the direct fact and no verdicts, and the run counts it as measured. No
            // primary name (a FINDER-discovered target) — no baseline, the funnel runs as before.
            val directOk = service.targets.firstOrNull()?.firstOrNull()?.let(direct) ?: false
            val results = if (directOk) {
                sawAnswer = true
                learned = true
                strategies.map { CheckResult(it, service.id, Verdict.UNCLEAR, null) }
            } else {
                check(service)
            }
            if (network() != home) throw Interrupted(CheckState.NETWORK)
            // CT-I07-16.1 (INV11.3, CZ-15): record the measured service before the after-control.
            // The control stops the run when the internet dies; it must not discard what was
            // already measured while the before-control still passed.
            if (results.any { it.verdict != Verdict.UNCLEAR }) learned = true
            onResults(service.id, results, directOk)
            controlPoint(learned)
        }
        // Finished is not the same as found out: when nothing at all came through, say that instead —
        // and tell apart whether any target answered anybody at all (INV11.19).
        if (learned) CheckState.DONE else if (sawAnswer) CheckState.NO_ANSWER else CheckState.NO_ADDRESS
    } catch (interrupted: Interrupted) {
        interrupted.state
    }

    /**
     * CT-I07-20.2 (INV11.22, A1-1): an INCONCLUSIVE control stops the run only before anything
     * was measured ([learned] false and no target ever answered). Once a service is measured,
     * a dead control no longer voids the run — the measurements happened while the earlier
     * before-control still passed (CT-I07-16.1/CZ-15), and later services simply come back
     * UNCLEAR. The old OFFLINE->NO_CONTROL and GOOGLE_SILENT strikes are retired: neither
     * claim ("no internet", "Google is silent") is provable from failed control probes.
     */
    private fun controlPoint(learned: Boolean) {
        if (control() == Probe.INCONCLUSIVE && !learned && !sawAnswer) throw Interrupted(CheckState.INCONCLUSIVE)
    }

    private fun check(service: CheckService): List<CheckResult> {
        // Video answers the same way every time (970 of 972 live connections), the API in 94 of 100: ask it twice.
        val targets = service.targets.mapIndexed { place, names ->
            Target(
                names.ifEmpty { found(service.id) }.toMutableList(),
                discovered = names.isEmpty(),
            )
        }
        var candidates = strategies
        targets.forEachIndexed { place, target ->
            select(service.id, target, candidates) { done -> if (place == 0) onProgress(progressOf(service.id, target, done, false)) }
            // CT-I07-10.1 (INV11.21, B8/P7): every name died in this run — cache addresses change on
            // the way, so ask FINDER once more (same pacing, through send) and re-select on the fresh
            // names. At most once per target per run. Preset names refresh too (owner preset_too: the
            // journal snapshot is the production case) — but only names of FINDER's own kind, googlevideo:
            // FINDER can only hand back those, so other preset targets are never replaced by strangers.
            if (!target.answered && !target.refreshed && (target.discovered || target.names.any(CheckTargets.VIDEO::matches))) {
                target.refreshed = true
                val fresh = found(service.id)
                if (fresh.isNotEmpty() && fresh != target.names) {
                    target.names.clear()
                    target.names += fresh
                    select(service.id, target, candidates) { done -> if (place == 0) onProgress(progressOf(service.id, target, done, false)) }
                }
            }
            // CT-I07-5.1 as redefined by CT-I07-7.2 (INV11.18/11.19, B4): a target that answered nobody
            // filters nobody — the funnel goes on. It still caps the verdict in confirm().
            if (target.answered) candidates = target.passed.keys.toList()
        }
        if (targets.none { it.answered }) {
            // CT-I07-5.2/7.2 (INV11.19): no target answered anybody — the addresses themselves did not answer.
            return strategies.map { CheckResult(it, service.id, Verdict.UNCLEAR, null) }
        }
        sawAnswer = true
        val best = candidates.sortedBy { bucket(slowest(targets, it)) }.take(BEST)
        if (best.isNotEmpty()) onProgress(progressOf(service.id, targets.first(), strategies.size, true))
        val good = confirm(service.id, targets, best)
        return strategies.map { strategy ->
            val verdict = when {
                targets.any { strategy in it.failed } -> Verdict.FAILS
                strategy in good -> good.getValue(strategy)
                strategy in candidates -> Verdict.PASSED
                else -> Verdict.UNCLEAR
            }
            CheckResult(strategy, service.id, verdict, slowest(targets, strategy).takeIf { verdict.rank >= Verdict.PASSED.rank })
        }
    }

    /**
     * One attempt for each of [candidates]. A failure counts only after somebody has come through at the
     * same name later in the run: on LTE there are minutes when nothing reaches the service (E499). So
     * after [DOUBT] failures in a row, and at the end, the first strategy that passed is asked again.
     */
    private fun select(service: String, target: Target, candidates: List<StrategyPoolEntry>, report: (Int) -> Unit) {
        val doubtful = ArrayList<StrategyPoolEntry>()
        fun vouched(): Boolean {
            val witness = target.passed.keys.firstOrNull() ?: return false
            val name = target.names.firstOrNull() ?: return false
            val well = (0..1).any { ask(witness, service, name)?.outcome == Outcome.OK }
            if (well) target.failed += doubtful
            doubtful.clear()
            return well
        }
        for ((place, strategy) in candidates.withIndex()) {
            report(place)
            var answer: Attempt? = null
            // CT-I07-7.1/7.2 (INV11.20, B4): the cursor is this strategy's own — NO_TCP and an engine
            // refusal move it to the next name, the name stays for the others. Only DNS removes.
            val tried = HashSet<String>()
            while (true) {
                val name = target.names.firstOrNull { it !in tried } ?: break
                tried += name
                answer = ask(strategy, service, name)
                // CT-I07-13.2 (INV11.23, B14): a blaming answer re-asks the same pair, up to
                // pairAttempts in all; the last answer stands. (Was: once, and only past target 1.)
                var tries = 1
                while (answer?.outcome?.blamesStrategy == true && tries < pairAttempts) {
                    answer = ask(strategy, service, name)
                    tries++
                }
                // Every address that was tried is worth a line on the screen, not only the last one.
                report(place)
                val outcome = answer?.outcome ?: break
                if (outcome != Outcome.DNS && outcome != Outcome.NO_TCP && outcome != Outcome.ENGINE_REFUSED) {
                    target.answered = true
                    break
                }
                if (outcome == Outcome.DNS) {
                    target.names.remove(name)
                    doubtful.clear()
                }
            }
            report(place)
            if (target.names.isEmpty()) return
            if (answer?.outcome == Outcome.OK) {
                target.passed.getOrPut(strategy) { ArrayList() } += answer.ms
                target.failed += doubtful
                doubtful.clear()
            } else if (answer?.outcome?.blamesStrategy == true) {
                doubtful += strategy
                if (doubtful.size >= DOUBT && target.passed.isNotEmpty() && !vouched()) return
            }
        }
        if (doubtful.isNotEmpty()) vouched()
        report(candidates.size)
    }

    /** Two more rounds. A round in which nobody came through at a name says nothing about anyone. */
    private fun confirm(service: String, targets: List<Target>, best: List<StrategyPoolEntry>): Map<StrategyPoolEntry, Verdict> {
        val rounds = HashMap<Pair<StrategyPoolEntry, Target>, Int>() // that counted, the selection is the first
        for (round in 1 until ROUNDS) for (target in targets) {
            if (target.names.isEmpty()) continue
            val name = target.names[round % target.names.size]
            val answers = best.shuffled(random).associateWith { ask(it, service, name) }
            if (answers.values.none { it?.outcome == Outcome.OK }) continue
            answers.forEach { (strategy, answer) ->
                if (answer?.outcome == Outcome.OK) target.passed.getValue(strategy) += answer.ms
                if (answer?.outcome == Outcome.OK || answer?.outcome?.blamesStrategy == true) {
                    rounds[strategy to target] = (rounds[strategy to target] ?: 0) + 1
                }
            }
        }
        return best.associateWith { strategy ->
            targets.map { target ->
                // CT-I07-5.1 (INV11.6/11.18): a dead target has no passes — 0 of the 1 selection ask:
                // neither WORKS (that needs every target) nor FAILS (it answered nobody, INV11.13).
                val passed = target.passed[strategy]?.size ?: 0
                val asked = 1 + (rounds[strategy to target] ?: 0)
                when {
                    passed >= NEEDED -> Verdict.WORKS
                    asked - passed >= NEEDED -> Verdict.FAILS
                    else -> Verdict.PASSED
                }
            }.minBy { it.rank }
        }
    }

    private fun found(service: String): List<String> = strategies.firstNotNullOfOrNull { strategy ->
        send(CheckService.FINDER) { find(strategy, service) }.takeIf { it.isNotEmpty() }
    }.orEmpty()

    private fun ask(strategy: StrategyPoolEntry, service: String, host: String): Attempt? {
        asking = host
        val answer = send(host) { attempt(strategy, service, host) }
        gate.completed(host, answer)
        lastOutcome = answer?.outcome?.wire
        // CT-I07-6.2 parity (B3): an engine refusal is the name not answering, like NO_TCP — B4 revisits.
        noTcpInARow = if (answer?.outcome == Outcome.NO_TCP || answer?.outcome == Outcome.ENGINE_REFUSED) noTcpInARow + 1 else 0
        return answer
    }

    /** The only place where a request leaves: pacing, the network and the stop button are checked here. */
    private fun <T> send(host: String, request: () -> T): T {
        while (true) {
            if (stopped()) throw Interrupted(CheckState.STOPPED)
            if (network() != home) throw Interrupted(CheckState.NETWORK)
            if (clock() - startedAt >= MAX_RUN_MS) throw Interrupted(CheckState.TIME)
            val wait = gate.tryAcquire(host)
            if (wait <= 0L) break
            sleep(wait.coerceIn(1, 1_000))
        }
        val answer = request()
        if (network() != home) throw Interrupted(CheckState.NETWORK)
        return answer
    }

    /** One line of what is going on right now. [target] tells how many strategies have come through so far. */
    private fun progressOf(service: String, target: Target, done: Int, confirming: Boolean) =
        CheckProgress(service, done, strategies.size, confirming, asking, lastOutcome, target.passed.size, noTcpInARow)

    private fun slowest(targets: List<Target>, strategy: StrategyPoolEntry): Long =
        targets.maxOf { target -> target.passed[strategy]?.sorted()?.let { it[it.size / 2] } ?: 0 }

    companion object {
        const val MAX_RUN_MS = 20 * 60_000L
        const val BEST = 5
        private const val ROUNDS = 3
        private const val NEEDED = 2
        private const val DOUBT = 5
        /** Differences below 100 ms are chance (E499): they must not change the order. */
        fun bucket(ms: Long): Long = ms / 100
    }
}
