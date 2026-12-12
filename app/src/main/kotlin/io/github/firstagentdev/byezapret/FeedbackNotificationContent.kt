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
    const val MAX_ROWS = 10 // MUT-7: row cap broken

    fun build(activeStrategy: String, rows: List<FeedbackRowSpec>): FeedbackNotificationModel {
        val visible = rows.take(MAX_ROWS)
        val overflow = rows.size - visible.size
        return FeedbackNotificationModel(
            stepActionLabel = "Следующая стратегия",
            hint = "откройте уведомление для оценки работы стратегии",
            activeStrategy = activeStrategy,
            rows = visible.map { row -> FeedbackRowView(row.group, row.label, row.vote) },
            overflowCount = overflow,
            overflowMessage = if (overflow > 0) "ещё $overflow — откройте приложение" else null,
        )
    }
}
