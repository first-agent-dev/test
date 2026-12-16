package dev.firstagent.androidbypass.acceptance

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.CONFIG_PREFS
import io.github.firstagentdev.byezapret.DiagnosticReportExporter
import io.github.firstagentdev.byezapret.DiagnosticsActivity
import io.github.firstagentdev.byezapret.DpiTelemetry
import io.github.firstagentdev.byezapret.TelemetryEvent
import io.github.firstagentdev.byezapret.TelemetryEventType
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** End-to-end Diagnostics evidence, export and diagnostics-only clear journey. */
@RunWith(AndroidJUnit4::class)
class DpiDiagnosticsAcceptanceTest {
    @Test
    fun telemetryJourneyRendersEvidenceStatesAndClearsOnlyDiagnostics() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
        val sentinelKey = "i06_diagnostics_acceptance_sentinel"
        prefs.edit().putString(sentinelKey, "keep-me").commit()
        val journal = DpiTelemetry.sink(context)
        journal.clear()
        journal.offer(
            TelemetryEvent(
                type = TelemetryEventType.ENGINE_RUN_READY,
                timestampMs = System.currentTimeMillis(),
                runId = 991L,
                payload = mapOf("silenceClass" to "NO_TRAFFIC", "plantedSecret" to "CANARY-SECRET"),
            ),
        )
        assertTrue(journal.flush())

        ActivityScenario.launch(DiagnosticsActivity::class.java).use { scenario ->
            onView(withText(org.hamcrest.Matchers.containsString("FRESH"))).check(matches(androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            onView(withText("Поделиться отчётом")).check(matches(androidx.test.espresso.matcher.ViewMatchers.isDisplayed()))
            onView(withText("Копировать отчёт")).perform(click())
            // Preview displays the projected report; planted fields remain absent from its allowlist.
            onView(withText("Предпросмотр / скрыть отчёт")).perform(click())
            scenario.onActivity { activity ->
                val report = DiagnosticReportExporter.build(journal.events(), "0123456789abcdef0123456789abcdef")
                assertTrue(report.fileJson.contains("NO_TRAFFIC"))
                assertTrue(!report.fileJson.contains("CANARY-SECRET"))
            }
            onView(withText("Очистить диагностику")).perform(click())
            onView(withText("Очистить")).perform(click())
        }
        assertTrue(journal.events().isEmpty())
        assertTrue("Unrelated preference survives diagnostics clear", prefs.getString(sentinelKey, null) == "keep-me")
        prefs.edit().remove(sentinelKey).commit()
    }
}
