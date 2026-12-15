package dev.firstagent.androidbypass.acceptance

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import org.hamcrest.Matchers.containsString
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.SessionStateStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiConfigAcceptanceTest {
    // Batch A fold (§11 #3): seam cleanup moves from a hand-rolled @After into the
    // shared cleanup rule — one unconditional teardown mechanism across the suite.
    @get:Rule
    val persistenceFaultCleanup = AcceptanceServiceCleanupRule {
        val testSeam = InstrumentationRegistry.getInstrumentation().targetContext
            .getSharedPreferences("byedpi.candidate.test", android.content.Context.MODE_PRIVATE)
        assertTrue("The injected persistence fault must not leak into later acceptance tests", testSeam.edit().clear().commit())
    }

    @Test
    fun rejectMalformedCliLineAndKeepLastGood() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = context.getSharedPreferences("byedpi.configuration", android.content.Context.MODE_PRIVATE)
        configuration.edit().clear().commit()
        val testSeam = context.getSharedPreferences("byedpi.candidate.test", android.content.Context.MODE_PRIVATE)
        testSeam.edit().clear().putString("fault", "last-good-persist").commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
            // E377: the active strategy lives in the Application-scoped orchestrator
            // and survives this test's prefs clear (the activity instance may be
            // reused), so the contract under test is "rejections leave the preview
            // untouched" — capture the baseline instead of assuming the neutral default.
            var baselinePreview = ""
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Preview label must exist before any rejection", noViewFoundException == null)
                baselinePreview = (view as TextView).text.toString()
            }
            assertTrue("Baseline preview must not be empty", baselinePreview.isNotBlank())

            InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("cli", "-s 2"))
            onView(withId(R.id.strategy_editor_open_button)).perform(scrollTo(), click())
            onView(withId(R.id.strategy_editor_add_clipboard_button)).perform(scrollTo(), click())
            pressBack()
            val priorSessionState = configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null)
            scenario.onActivity { activity ->
                val container = activity.findViewById<LinearLayout>(R.id.settings_strategy_list)
                (container.getChildAt(0) as TextView).performClick()
            }
            assertTrue("The persist-failure path must surface its error", awaitError(scenario, "Не удалось сохранить активную конфигурацию"))
            onView(withId(R.id.validation_error))
                .check(matches(withText(R.string.last_good_persist_failed)))
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Preview label must survive the persist fault", noViewFoundException == null)
                assertEquals(
                    "Persist fault must not change the preview label",
                    baselinePreview,
                    (view as TextView).text.toString(),
                )
            }
            assertEquals(
                "Failed persistence must not write the session state (SSOT key)",
                priorSessionState,
                configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
            )

            assertTrue("The injected persistence fault must be cleared before malformed syntax is tested", testSeam.edit().clear().commit())
            onView(withId(R.id.strategy_editor_open_button)).perform(scrollTo(), click())
            InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("cli", "-s banana"))
            onView(withId(R.id.strategy_editor_add_clipboard_button)).perform(scrollTo(), click())
            onView(withId(R.id.strategy_editor_status))
                .check(matches(withText(containsString("отклонена"))))
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Preview label must survive the malformed rejection", noViewFoundException == null)
                assertEquals(
                    "Malformed rejection must not change the preview label",
                    baselinePreview,
                    (view as TextView).text.toString(),
                )
            }
        }
    }

    private fun awaitError(scenario: ActivityScenario<MainActivity>, expected: String): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = activity.findViewById<TextView>(R.id.validation_error).text.toString()
            }
            if (expected in current) return true
            Thread.sleep(50)
        }
        return false
    }
}
