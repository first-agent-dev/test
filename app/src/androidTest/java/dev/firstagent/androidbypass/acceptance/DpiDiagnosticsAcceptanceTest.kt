package dev.firstagent.androidbypass.acceptance

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.CONFIG_PREFS
import io.github.firstagentdev.byezapret.DiagnosticReportExporter
import io.github.firstagentdev.byezapret.DiagnosticsActivity
import io.github.firstagentdev.byezapret.DiagnosticsExportActions
import io.github.firstagentdev.byezapret.DpiFeedbackStore
import io.github.firstagentdev.byezapret.DpiTelemetry
import io.github.firstagentdev.byezapret.EvidenceState
import io.github.firstagentdev.byezapret.FeedbackRecord
import io.github.firstagentdev.byezapret.FeedbackVote
import io.github.firstagentdev.byezapret.NetworkType
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.SharedPrefsFeedbackPersistence
import io.github.firstagentdev.byezapret.SharedSessionStateWriter
import io.github.firstagentdev.byezapret.SessionLoadResult
import io.github.firstagentdev.byezapret.SessionState
import io.github.firstagentdev.byezapret.SessionStateStore
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import io.github.firstagentdev.byezapret.strategyHashOf
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.hamcrest.Matchers.containsString
import org.hamcrest.Matchers.not

private const val DIAGNOSTICS_ACCEPTANCE_TAG = "DpiDiagnosticsAcceptance"

private fun sensitivityMarkerSummary(description: ClipDescription?): String {
    val extras = description?.extras
    val keys = extras?.keySet()?.sorted().orEmpty()
    val sensitive = extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
    return "descriptionPresent=${description != null}, extrasPresent=${extras != null}, keys=$keys, sensitive=$sensitive"
}

/** CT-I06-1.8/1.9: user-visible Diagnostics export, evidence and diagnostics-only Clear. */
@RunWith(AndroidJUnit4::class)
class DpiDiagnosticsAcceptanceTest {
    @Suppress("DEPRECATION")
    @Test
    fun telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val journal = DpiTelemetry.sink(context)
        val clipboard = requireNotNull(context.getSystemService(ClipboardManager::class.java))
        val previousClip = clipboard.primaryClip
        var clipboardChanged = false
        val configPrefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val feedbackStore = DpiFeedbackStore(SharedPrefsFeedbackPersistence(configPrefs))
        val sessionWriter = SharedSessionStateWriter(configPrefs)
        val sessionSentinel = SessionState("-f-1 -Qr", listOf("youtube.test"))
        val sessionKeys = listOf(
            SessionStateStore.KEY_SESSION_STATE_JSON,
            SessionStateStore.KEY_LAST_GOOD_PRESET_JSON,
            SessionStateStore.KEY_LAST_GOOD_ARGUMENTS,
            SessionStateStore.KEY_LAST_GOOD_ARGV_JSON,
            SessionStateStore.KEY_LAST_GOOD_LABEL,
        )
        val previousSessionValues: Map<String, Any?> = sessionKeys.associateWith { key ->
            configPrefs.all[key]?.let { value -> if (value is Set<*>) value.toSet() else value }
        }
        val vote = FeedbackRecord(
            sessionRunId = 991L,
            timestamp = System.currentTimeMillis(),
            group = "youtube",
            vote = FeedbackVote.CONFIRMED,
            strategyId = "diagnostics-acceptance",
            strategyHash = strategyHashOf("diagnostics-acceptance-${UUID.randomUUID()}"),
            networkType = NetworkType.WIFI,
            activeDomainSetHash = "acceptance-scope",
            engineRevision = "acceptance",
        )
        val previousVote = feedbackStore.votesForStrategy(vote.strategyHash)[vote.group]
        val reportNonce = "0123456789abcdef0123456789abcdef"
        val clipboardProbeNonce = "11112222333344445555666677778888"
        val nextReportNonce = "fedcba9876543210fedcba9876543210"
        val finalReportNonce = "00112233445566778899aabbccddeeff"
        var testFailure: Throwable? = null

        try {
            assertTrue("start from a clean diagnostics journal", journal.clear())
            assertTrue("start from a clean report cache", DiagnosticsExportActions.clearReportCache(context))
            assertTrue("seed a valid runtime session through its product writer", sessionWriter.write(sessionSentinel))
            assertEquals(SessionLoadResult.Valid(sessionSentinel), sessionWriter.read())
            val seeded = feedbackStore.toggleTyped(vote)
            assertTrue("seed a real product vote through its store", seeded.persisted)
            assertEquals(
                "the acceptance vote is visible before entering Diagnostics",
                vote.vote,
                feedbackStore.votesForStrategy(vote.strategyHash)[vote.group],
            )

            journal.offer(
                TelemetryEvent(
                    type = TelemetryEventType.ENGINE_RUN_READY,
                    timestampMs = System.currentTimeMillis(),
                    runId = vote.sessionRunId,
                    payload = mapOf("silenceClass" to "NO_TRAFFIC", "plantedSecret" to "CANARY-SECRET"),
                ),
            )
            assertTrue("journey starts only after the telemetry row is durable", journal.flush())

            ActivityScenario.launch(DiagnosticsActivity::class.java).use {
                onView(withId(R.id.diagnostics_body))
                    .check(matches(withText(containsString(EvidenceState.FRESH.name))))
                onView(withId(R.id.diagnostics_share_button)).check(matches(isDisplayed()))
                onView(withId(R.id.diagnostics_save_button)).check(matches(isDisplayed()))

                clipboardChanged = true
                val probeReport = DiagnosticReportExporter.build(journal.events(), clipboardProbeNonce)
                val preparedClip = DiagnosticsExportActions.createClipboardClip(
                    probeReport.clipboardJson,
                    context.getString(R.string.diagnostics_clip_label),
                )
                val sensitiveBeforeWrite = preparedClip.description.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
                Log.i(
                    DIAGNOSTICS_ACCEPTANCE_TAG,
                    "prepared clipboard clip before setPrimaryClip: ${sensitivityMarkerSummary(preparedClip.description)}",
                )
                clipboard.setPrimaryClip(preparedClip)
                val directRoundTripClip = clipboard.primaryClip
                val sensitiveAfterDirectRead = directRoundTripClip?.description?.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
                Log.i(
                    DIAGNOSTICS_ACCEPTANCE_TAG,
                    "clipboard immediately after direct read: ${sensitivityMarkerSummary(directRoundTripClip?.description)}",
                )

                onView(withId(R.id.diagnostics_copy_button)).perform(click())
                val clip = clipboard.primaryClip
                assertNotNull("Copy places a report on the system clipboard", clip)
                val copied = clip!!.getItemAt(0).text.toString()
                assertTrue("the allowlisted event remains useful", copied.contains("NO_TRAFFIC"))
                assertFalse("planted fields never leave through Copy", copied.contains("CANARY-SECRET"))
                val sensitiveAfterUiCopy = clip.description.extras
                    ?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
                Log.i(
                    DIAGNOSTICS_ACCEPTANCE_TAG,
                    "clipboard read after Diagnostics Copy: ${sensitivityMarkerSummary(clip.description)}",
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    assertTrue(
                        "the clipboard marks diagnostic content sensitive on supported Android versions; " +
                            "beforeWrite=$sensitiveBeforeWrite, directRead=$sensitiveAfterDirectRead, " +
                            "uiRead=$sensitiveAfterUiCopy; prepared=${sensitivityMarkerSummary(preparedClip.description)}, " +
                            "direct=${sensitivityMarkerSummary(directRoundTripClip?.description)}, " +
                            "ui=${sensitivityMarkerSummary(clip.description)}",
                        sensitiveBeforeWrite && sensitiveAfterDirectRead && sensitiveAfterUiCopy,
                    )
                }
                assertEquals(
                    "Copy preserves the user's vote",
                    FeedbackVote.CONFIRMED,
                    feedbackStore.votesForStrategy(vote.strategyHash)[vote.group],
                )

                onView(withId(R.id.diagnostics_preview_button)).perform(click())
                onView(withId(R.id.diagnostics_body))
                    .check(matches(withText(containsString("NO_TRAFFIC"))))
                    .check(matches(withText(not(containsString("CANARY-SECRET")))))

                val savedIntent = DiagnosticsExportActions.createSaveIntent(
                    context.getString(R.string.diagnostics_export_file_name),
                )
                assertEquals("Save remains a user-selected SAF destination", Intent.ACTION_CREATE_DOCUMENT, savedIntent.action)
                assertTrue(savedIntent.categories?.contains(Intent.CATEGORY_OPENABLE) == true)
                assertEquals("application/json", savedIntent.type)

                val report = DiagnosticReportExporter.build(journal.events(), reportNonce)
                val firstShare = requireNotNull(
                    DiagnosticsExportActions.createShareIntent(
                        context,
                        report,
                        context.getString(R.string.diagnostics_clip_label),
                    ),
                )
                val firstUri = requireNotNull(firstShare.clipData?.getItemAt(0)?.uri)
                assertEquals("Share uses ACTION_SEND", Intent.ACTION_SEND, firstShare.action)
                assertEquals("Share uses a content URI, never a file URI", "content", firstUri.scheme)
                assertEquals("Share carries only a transient read grant", Intent.FLAG_GRANT_READ_URI_PERMISSION, firstShare.flags)
                assertEquals("Share exports JSON", "application/json", firstShare.type)
                val firstJson = readContentUri(context, firstUri)
                assertNotNull("the FileProvider URI resolves to the private report", firstJson)
                assertTrue(firstJson!!.contains("NO_TRAFFIC"))
                assertFalse(firstJson.contains("CANARY-SECRET"))

                val nextShare = requireNotNull(
                    DiagnosticsExportActions.createShareIntent(
                        context,
                        DiagnosticReportExporter.build(journal.events(), nextReportNonce),
                        context.getString(R.string.diagnostics_clip_label),
                    ),
                )
                val nextUri = requireNotNull(nextShare.clipData?.getItemAt(0)?.uri)
                assertFalse("the next file export removes the prior cache report", canReadContentUri(context, firstUri))
                assertTrue("the new content URI remains readable", canReadContentUri(context, nextUri))

                clipboardChanged = true
                onView(withId(R.id.diagnostics_copy_button)).perform(click())
                assertFalse("clipboard export also clears the previous share cache", canReadContentUri(context, nextUri))
                assertEquals(
                    "repeated Copy preserves the user's vote",
                    FeedbackVote.CONFIRMED,
                    feedbackStore.votesForStrategy(vote.strategyHash)[vote.group],
                )
                val finalShare = requireNotNull(
                    DiagnosticsExportActions.createShareIntent(
                        context,
                        DiagnosticReportExporter.build(journal.events(), finalReportNonce),
                        context.getString(R.string.diagnostics_clip_label),
                    ),
                )
                val finalUri = requireNotNull(finalShare.clipData?.getItemAt(0)?.uri)
                assertTrue("a final report is available before Clear", canReadContentUri(context, finalUri))

                onView(withId(R.id.diagnostics_clear_button)).perform(scrollTo(), click())
                onView(withText(R.string.diagnostics_clear_title))
                    .inRoot(isDialog())
                    .check(matches(isDisplayed()))
                onView(withText(R.string.diagnostics_clear_confirm))
                    .inRoot(isDialog())
                    .perform(click())
                assertTrue("Clear removes only telemetry rows", journal.events().isEmpty())
                assertEquals(
                    "the user's vote survives Clear",
                    FeedbackVote.CONFIRMED,
                    feedbackStore.votesForStrategy(vote.strategyHash)[vote.group],
                )
                assertEquals(
                    "the active runtime session survives diagnostics Clear",
                    SessionLoadResult.Valid(sessionSentinel),
                    sessionWriter.read(),
                )
                assertFalse("Clear removes the private share cache", canReadContentUri(context, finalUri))
                onView(withId(R.id.diagnostics_body))
                    .check(matches(withText(containsString(EvidenceState.NOT_RUN.name))))
            }
        } catch (failure: Throwable) {
            testFailure = failure
            throw failure
        } finally {
            val cleanupFailures = mutableListOf<String>()
            if (clipboardChanged && !runCatching {
                    if (previousClip == null) clipboard.clearPrimaryClip() else clipboard.setPrimaryClip(previousClip)
                }.isSuccess
            ) cleanupFailures += "clipboard"
            if (!runCatching { journal.clear() }.getOrDefault(false)) cleanupFailures += "journal"
            if (!runCatching { DiagnosticsExportActions.clearReportCache(context) }.getOrDefault(false)) {
                cleanupFailures += "report cache"
            }
            if (!restorePreferences(configPrefs, previousSessionValues)) cleanupFailures += "runtime session"
            if (!restoreVote(feedbackStore, vote, previousVote)) cleanupFailures += "vote sentinel"
            if (cleanupFailures.isNotEmpty()) {
                val cleanupFailure = AssertionError("test cleanup failed for: $cleanupFailures")
                val originalFailure = testFailure
                if (originalFailure == null) throw cleanupFailure else originalFailure.addSuppressed(cleanupFailure)
            }
        }
    }

    private fun restorePreferences(prefs: SharedPreferences, snapshot: Map<String, Any?>): Boolean = runCatching {
        val editor = prefs.edit()
        snapshot.forEach { (key, value) ->
            when (value) {
                null -> editor.remove(key)
                is String -> editor.putString(key, value)
                is Boolean -> editor.putBoolean(key, value)
                is Float -> editor.putFloat(key, value)
                is Int -> editor.putInt(key, value)
                is Long -> editor.putLong(key, value)
                is Set<*> -> {
                    require(value.all { it is String }) { "unsupported SharedPreferences set value" }
                    editor.putStringSet(key, value.filterIsInstance<String>().toMutableSet())
                }
                else -> error("unsupported SharedPreferences value for $key")
            }
        }
        editor.commit()
    }.getOrDefault(false)

    private fun restoreVote(
        store: DpiFeedbackStore,
        record: FeedbackRecord,
        previousVote: FeedbackVote?,
    ): Boolean = runCatching {
        val currentVote = store.votesForStrategy(record.strategyHash)[record.group]
        if (currentVote == previousVote) return@runCatching true
        val toggle = record.copy(vote = previousVote ?: currentVote ?: record.vote)
        store.toggleTyped(toggle).persisted &&
            store.votesForStrategy(record.strategyHash)[record.group] == previousVote
    }.getOrDefault(false)

    private fun readContentUri(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
        }.getOrNull()

    private fun canReadContentUri(context: Context, uri: Uri): Boolean =
        runCatching { context.contentResolver.openInputStream(uri)?.use { it.read() >= 0 } == true }
            .getOrDefault(false)
}
