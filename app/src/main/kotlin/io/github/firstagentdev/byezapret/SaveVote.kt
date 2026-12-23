package io.github.firstagentdev.byezapret

import android.content.Context
import android.util.Log
import java.io.File

internal fun Context.feedbackHistory() = FeedbackHistoryLog(File(noBackupFilesDir, "feedback-history.tsv"))

/**
 * The one way a vote enters the app (CT-I06-6.3), used by the panel and by the shade.
 * Returns false when the vote itself could not be saved.
 */
internal fun Context.saveVote(record: FeedbackRecord, strategyLine: String): Boolean {
    val store = DpiFeedbackStore(SharedPrefsFeedbackPersistence(getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)))
    val result = feedbackHistory().accept(store, record, strategyLine)
    if (!result.vote.persisted) return false
    if (!result.historySaved) Log.w("FeedbackHistory", "vote saved, history line lost")
    DpiTelemetry.recordAcceptedVote(this, record.sessionRunId, record.group, record.vote, result.vote, record.strategyHash.take(12))
    return true
}
