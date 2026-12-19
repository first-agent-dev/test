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
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Stopped-stage + malformed-input rejection contract (reviewed 2026-12-19): a row tap
 * while stopped STAGES the selection through the switch owner — it has no session-state
 * write path on the spot (last-good commits on matching READY, and write-failure
 * handling lives there). This replaces the retired persist-fault seam premise: the old
 * test expected a persistence error from the selection tap, an operation that no longer
 * persists anything. Malformed CLI input is rejected without touching the staged
 * preview or the persisted last-good.
 */
@RunWith(AndroidJUnit4::class)
class DpiConfigAcceptanceTest {
    @Test
    fun rejectMalformedCliLineAndKeepLastGood() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = context.getSharedPreferences("byedpi.configuration", android.content.Context.MODE_PRIVATE)
        configuration.edit().clear().commit()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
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
            // Staged selection renders the selected SOURCE LINE at once (never an
            // engine-revision-only wait)…
            assertTrue(
                "Staged selection must anchor the selected source line",
                awaitText(scenario, R.id.strategy_pool_status, "-s 2"),
            )
            // …but the tap writes no session state: staged, not persisted.
            assertEquals(
                "A stopped selection must not write session state (staged, not persisted)",
                priorSessionState,
                configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
            )
            var stagedPreview = ""
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Staged preview must exist", noViewFoundException == null)
                stagedPreview = (view as TextView).text.toString()
            }
            assertTrue("Staged preview must not be empty", stagedPreview.isNotBlank())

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
                    "Malformed rejection must not change the staged preview",
                    stagedPreview,
                    (view as TextView).text.toString(),
                )
            }
            assertEquals(
                "Malformed rejection must not write the session state (SSOT key)",
                priorSessionState,
                configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
            )
        }
    }

    private fun awaitText(scenario: ActivityScenario<MainActivity>, viewId: Int, needle: String): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = activity.findViewById<TextView>(viewId).text.toString()
            }
            if (needle in current) return true
            Thread.sleep(50)
        }
        return false
    }
}
