package io.github.firstagentdev.byezapret

/**
 * CT-I05-6.4 (Phase C, STEP-I05-6.3): terminal result of one engine run.
 */
internal enum class RunResult { READY, FAILED, STOPPED }

/** Profile key of a run: network × domain-set hash × engine revision (moved from the deleted StrategyPoolStore). */
internal data class PoolProfileKey(
    val networkType: NetworkType,
    val activeDomainSetHash: String,
    val engineRevision: String,
)

/** One appended journal record — the run history atom (CT-I05-6.4). */
internal data class RunJournalEntry(
    val runId: Long,
    val strategyId: String,
    val strategyHash: String,
    val line: String,
    val profileKey: PoolProfileKey,
    val startedAt: Long,
    val endedAt: Long,
    val result: RunResult,
)

/** Raw string persistence (SharedPreferences-backed in production, fake on JVM). */
internal interface RunJournalPersistence {
    fun read(): String?

    /** Commit-checked atomic write; `false` must leave prior state intact. */
    fun write(rawJson: String): Boolean
}

/**
 * Append-only bounded run journal (CT-I05-6.4): cap [MAX_ENTRIES] with oldest-first
 * eviction, corrupt payloads fail closed to empty and recover on the next append.
 * Single writer = EngineOrchestrator at accepted engine terminals; readers derive
 * the stepping position (Q63 DECIDED = A — this journal absorbed StrategyPoolStore).
 */
internal class RunJournal(
    private val persistence: RunJournalPersistence,
    private val strategyIdOf: (String) -> String = { STRATEGY_ID_CUSTOM },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        const val MAX_ENTRIES = 100
    }

    /** Append one terminal run; `false` = persistence rejected the write (state intact). */
    fun record(
        runId: Long,
        line: String,
        profileKey: PoolProfileKey,
        startedAt: Long,
        result: RunResult,
    ): Boolean = TODO("CT-I05-6.4")

    /**
     * Last READY entry of [profileKey] whose line is still in [entries] — the
     * line-keyed stepping position (Q61 reorder-safe); null = nothing to derive.
     */
    fun lastReadyCatalogLine(profileKey: PoolProfileKey, entries: List<StrategyPoolEntry>): String? =
        TODO("CT-I05-6.4")

    /** Read-only view in append order (oldest first). */
    fun entries(): List<RunJournalEntry> = TODO("CT-I05-6.4")
}
