package dev.firstagent.androidbypass.acceptance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.SessionStateStore
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiPresetAcceptanceTest {
    @Test
    fun importBoundedCommunityLineAndShowTypedGroups() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
            submit(scenario, DpiPresetFixtures.BOUNDED_GROUPED_CLI)
            assertTrue(
                "Typed preset must become active only after native dry validation",
                awaitActiveStrategy(scenario, DpiPresetFixtures.REVISION, "-s-20000:17:20000+nmh"),
            )

            onView(withId(R.id.strategy_preview_label)).check(
                matches(
                    allOf(
                        withText(containsString("ByeDPI")),
                        withText(containsString("e2684772fbda45f2ff4fc220922a010370534216")),
                        withText(containsString("split(offset=-16384")),
                        withText(containsString("repeat=16")),
                        withText(containsString("step=16384")),
                        withText(containsString("fallback")),
                    ),
                ),
            )
            onView(withId(R.id.strategy_preview_label))
                .check(matches(withText(containsString(DpiPresetFixtures.REVISION))))
            onView(withId(R.id.validation_error)).check(
                matches(
                    allOf(
                        withText(containsString("16384")),
                        withText(containsString("16")),
                        withText(containsString("суффикс")),
                    ),
                ),
            )
            assertTrue("Preview parsing must not start the listener", isListenerClosed())
        }
    }

    @Test
    fun importPresetAndNativeDryValidateWithoutStartingListener() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
            submit(scenario, DpiPresetFixtures.ORDERED_CLI)
            assertTrue(
                "Imported preset must be activated only after pinned native validation",
                awaitActiveStrategy(scenario, DpiPresetFixtures.REVISION, "-s3 -s8"),
            )
            onView(withId(R.id.strategy_preview_label))
                .check(matches(withText(containsString(DpiPresetFixtures.REVISION))))
            assertTrue("Native dry validation must not open the proxy listener", isListenerClosed())
            onView(withId(R.id.proxy_status))
                .check(matches(withText(R.string.proxy_stopped)))
        }
    }

    @Test
    fun rejectIpSetAndUnknownFlagsWithoutChangingActivePreset() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val configuration = context.getSharedPreferences("byedpi.configuration", Context.MODE_PRIVATE)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
            // Q67 staging contract (reviewed 2026-12-19): a stopped selection is staged
            // through the switch owner — the tap has no session-state write path, and
            // last-good commits only on matching READY. Rejected input must leave the
            // staged preview AND the persisted last-good untouched.
            val priorPersistedState = configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null)
            submit(scenario, DpiPresetFixtures.ORDERED_CLI)
            assertTrue(
                "Accepted preset must become active after native dry validation",
                awaitActiveStrategy(scenario, DpiPresetFixtures.REVISION, "-s3 -s8"),
            )
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Typed preview label was not found", noViewFoundException == null)
                val summary = (view as TextView).text.toString()
                val firstSplit = summary.indexOf("split(offset=3")
                val secondSplit = summary.indexOf("split(offset=8")
                assertTrue("Repeated split operations must keep their order", firstSplit >= 0 && secondSplit > firstSplit)
            }
            onView(withId(R.id.strategy_preview_label))
                .check(matches(withText(containsString(DpiPresetFixtures.REVISION))))
            assertEquals(
                "A stopped selection must not write session state (staged, not persisted)",
                priorPersistedState,
                configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
            )

            onView(withId(R.id.strategy_editor_open_button)).perform(scrollTo(), click())
            // E379: CT-I05-5.1 (slot A) made unknown flags skip+warn instead of
            // rejecting, and '-j :addr' is a pinned-engine option, so the old
            // fixtures are accepted now. Drive the remaining parser-level hard
            // rejects: '-H' (typed reject toward slot B) and shell metachar ';'.
            listOf("-s3 -H", "-s3 ; -s8").forEach { invalidLine ->
                submitFromEditor(scenario, invalidLine)
                onView(withId(R.id.strategy_editor_status))
                    .check(matches(withText(containsString("отклонена"))))
                onView(withId(R.id.strategy_preview_label))
                    .check(matches(withText(containsString(DpiPresetFixtures.REVISION))))
                onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                    assertTrue("Rejected input must preserve the previous preview", noViewFoundException == null)
                    val summary = (view as TextView).text.toString()
                    assertTrue(summary.contains("split(offset=3") && summary.contains("split(offset=8"))
                }
                assertEquals(
                    "Rejected CLI must preserve exact persisted session state: $invalidLine",
                    priorPersistedState,
                    configuration.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null),
                )
                assertTrue("Rejected preview must not start the listener", isListenerClosed())
            }
        }
    }

    private fun awaitActiveStrategy(
        scenario: ActivityScenario<MainActivity>,
        expected: String,
        sourceLine: String = "",
    ): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            var label = ""
            var status = ""
            scenario.onActivity { activity ->
                label = activity.findViewById<TextView>(R.id.strategy_preview_label).text.toString()
                status = activity.findViewById<TextView>(R.id.strategy_pool_status).text.toString()
            }
            // Review finding: waiting on the engine revision alone can latch onto a
            // different strategy that shares the pinned revision — require the selected
            // SOURCE LINE too when the caller knows it.
            if (expected in label && (sourceLine.isEmpty() || sourceLine in status)) return true
            Thread.sleep(50)
        }
        return false
    }

    /**
     * UX-L3: кнопки импорта больше нет. Подача = буфер обмена → редактор (🔧) →
     * тап по первой строке (добавленная стратегия становится первой, UX-P1).
     * Отклонённая строка остаётся в редакторе: статус виден, ничего не применяется.
     */
    private fun submit(scenario: ActivityScenario<MainActivity>, cliLine: String) {
        onView(withId(R.id.strategy_editor_open_button)).perform(scrollTo(), click())
        if (submitFromEditor(scenario, cliLine)) {
            pressBack()
            tapFirstStrategy(scenario)
        }
    }

    /** Возвращает true, если строка добавлена в список (false → отклонена, статус в редакторе). */
    private fun submitFromEditor(scenario: ActivityScenario<MainActivity>, cliLine: String): Boolean {
        InstrumentationRegistry.getInstrumentation().targetContext
            .getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("cli", cliLine))
        onView(withId(R.id.strategy_editor_add_clipboard_button)).perform(scrollTo(), click())
        var status = ""
        scenario.onActivity { activity ->
            status = activity.findViewById<TextView>(R.id.strategy_editor_status).text.toString()
        }
        return status.isEmpty()
    }

    private fun tapFirstStrategy(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            val container = activity.findViewById<LinearLayout>(R.id.settings_strategy_list)
            (container.getChildAt(0) as TextView).performClick()
        }
    }

    private fun isListenerClosed(): Boolean {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress("127.0.0.1", 1080), 250)
            false
        } catch (_: IOException) {
            true
        } finally {
            runCatching { socket.close() }
        }
    }
}
