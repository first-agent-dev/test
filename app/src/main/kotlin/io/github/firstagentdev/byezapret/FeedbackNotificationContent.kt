package io.github.firstagentdev.byezapret

/** One notification row input: enabled group + its current vote (null = UNTESTED). */
internal data class FeedbackRowSpec(
    val group: String,
    val label: String,
    val vote: FeedbackVote?,
)

internal data class FeedbackRowView(
    val group: String,
    val label: String,
    val vote: FeedbackVote?,
    /** CT-I05-3.5 N4: which 👍/👎 side must render as selected. */
    val upSelected: Boolean,
    val downSelected: Boolean,
)

/**
 * Render model for the feedback notification (wiring in SLICE-I05-3.2):
 * compact action + hint, expanded rows capped at [FeedbackNotificationContent.MAX_ROWS]
 * with an overflow line for the rest.
 */
internal data class FeedbackNotificationModel(
    val stepActionLabel: String,
    val hint: String,
    val activeStrategy: String,
    val rows: List<FeedbackRowView>,
    val overflowCount: Int,
    val overflowMessage: String?,
)

/**
 * Pure content function for the strategy-feedback notification — JVM-tested,
 * no Android types: compact = step action + evaluation hint; expanded shows at
 * most 6 rows (enabled built-in groups + synthetic custom) and «ещё N» beyond
 * the cap.
 */
internal object FeedbackNotificationContent {
    const val MAX_ROWS = 6

    /**
     * CT-I05-6.3 (D1): one-line shade anchor — `#<number> <flags>` when the line has a
     * 1-based Catalog position, bare flags otherwise (line outside the catalog).
     * Never the full summary.
     */
    fun strategyAnchor(line: String, number: Int?): String =
        number?.let { "#$it $line" } ?: line

    fun build(activeStrategy: String, rows: List<FeedbackRowSpec>): FeedbackNotificationModel {
        val visible = rows.take(MAX_ROWS)
        val overflow = rows.size - visible.size
        return FeedbackNotificationModel(
            stepActionLabel = "Следующая стратегия",
            hint = "откройте уведомление для оценки работы стратегии",
            activeStrategy = activeStrategy,
            rows = visible.map { row ->
                FeedbackRowView(
                    group = row.group,
                    label = row.label,
                    vote = row.vote,
                    upSelected = row.vote == FeedbackVote.CONFIRMED,
                    downSelected = row.vote == FeedbackVote.REJECTED,
                )
            },
            overflowCount = overflow,
            overflowMessage = if (overflow > 0) "ещё $overflow — откройте приложение" else null,
        )
    }
}
