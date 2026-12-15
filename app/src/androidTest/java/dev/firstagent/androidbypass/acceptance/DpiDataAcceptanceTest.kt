package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.os.ResultReceiver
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
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.SessionLoadResult
import io.github.firstagentdev.byezapret.SessionMaterializeResult
import io.github.firstagentdev.byezapret.SessionStateStore
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiDataAcceptanceTest {
    @Test
    fun composeDomainsAndRejectUnsupportedEntries() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
            expandHostlist(scenario)
            onView(withId(R.id.hostlist_input)).perform(
                scrollTo(),
                replaceText("Example.COM\nBÜCHER.example\nexample.com"),
                closeSoftKeyboard(),
            )
            tapFirstStrategy(scenario)
            assertTrue("Native validation must accept the typed domain composition", awaitActiveLabel(scenario, "hostlist 2 domain(s)"))
            onView(withId(R.id.strategy_preview_label)).check(matches(withText(containsString("hostlist 2 domain(s)"))))

            val priorLabel = readActiveLabel(scenario)
            val priorPersistedArgv = readPersistedSessionArgv(context)
            assertTrue("Valid hostlist import must persist exact ordered last-good argv", priorPersistedArgv.isNotEmpty())
            listOf("example.com/24", "192.168.1.1", "https://example.com", "bad_label.example").forEach { invalid ->
                expandHostlist(scenario)
                onView(withId(R.id.hostlist_input)).perform(scrollTo(), replaceText(invalid), closeSoftKeyboard())
                // The stale edit itself invalidates the preview (previewInvalidatingWatcher):
                // the label must not claim the typed text before the tap is even evaluated.
                val labelAfterEdit = readActiveLabel(scenario)
                assertEquals(
                    "A stale hostlist edit must invalidate the visible preview",
                    context.getString(R.string.strategy_preview_empty),
                    labelAfterEdit,
                )
                tapFirstStrategy(scenario)
                val validationMessage = readPoolStatus(scenario)
                assertTrue(
                    "Hostlist validation must reject unsupported entry: $invalid",
                    validationMessage.contains("Некорректный домен"),
                )
                assertEquals(
                    "A rejected hostlist must not mutate the visible preview: $invalid",
                    labelAfterEdit,
                    readActiveLabel(scenario),
                )
                assertEquals(
                    "Rejected hostlist must preserve exact persisted last-good argv: $invalid",
                    priorPersistedArgv,
                    readPersistedSessionArgv(context),
                )
            }
            // Rejection never destroyed the last-good composition: re-applying it restores
            // the exact previous label (CT-I02-S3.1: rejection = no active-data replacement).
            expandHostlist(scenario)
            onView(withId(R.id.hostlist_input)).perform(
                scrollTo(),
                replaceText("Example.COM\nBÜCHER.example\nexample.com"),
                closeSoftKeyboard(),
            )
            tapFirstStrategy(scenario)
            assertTrue(
                "Re-applying the last-good composition must restore its preview",
                awaitActiveLabel(scenario, "hostlist 2 domain(s)"),
            )
            assertEquals(
                "Re-applying the last-good composition must restore the exact label",
                priorLabel,
                readActiveLabel(scenario),
            )
            assertTrue("Import preview must not start the engine listener", isListenerClosed())
        }
    }

    /**
     * CT-I02-S3.1 / TEST-I02-3.2 / INV4 + Q34/Q35.
     * Accessibility descriptions are the stable semantic seam; implementation may choose
     * any button layout/copy while preserving these user-facing actions and result meanings.
     */
    @Test
    fun manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                expandHostlist(scenario)
                onView(withId(R.id.hostlist_input)).perform(scrollTo(), replaceText("baseline.example"), closeSoftKeyboard())
                tapFirstStrategy(scenario)
                assertTrue("Explicit baseline Import must persist the typed configuration", awaitActiveLabel(scenario, "hostlist 1 domain(s)"))
                val baselineLabel = readActiveLabel(scenario)
                val baselineArguments = readLastGoodArguments(context)
                assertTrue("Manual reports need a persisted last-good baseline", baselineArguments.isNotEmpty())
                pressBack()
                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue("Baseline Proxy must reach a real SOCKS5 greeting", awaitSocks5Greeting())

                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                expandHostlist(scenario)
                onView(withId(R.id.hostlist_input)).perform(scrollTo(), replaceText("example.com"), closeSoftKeyboard())

                reportCandidateOutcome(
                    "Проверить кандидата",
                    "Я проверил: сработало",
                    "Пользователь сообщил: настройка сработала",
                )
                assertTrue(
                    "Manual success must complete recovery before the draft can be left behind",
                    awaitVisibleSemantic("Предыдущая конфигурация восстановлена", 12_000),
                )
                assertNoMeasuredOrYoutubeClaims()
                pressBack()
                assertEquals("A manual success report must not promote the draft", baselineLabel, readActiveLabel(scenario))
                assertEquals("Manual success must preserve persisted last-good argv", baselineArguments, readLastGoodArguments(context))
                assertTrue("Manual success must restore the prior SOCKS runtime", awaitSocks5Greeting())

                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                reportCandidateOutcome(
                    "Проверить кандидата",
                    "Не помогло",
                    "Пользователь сообщил: результата нет",
                )
                assertTrue(
                    "Manual no-success must complete recovery before the draft can be left behind",
                    awaitVisibleSemantic("Предыдущая конфигурация восстановлена", 12_000),
                )
                assertNoMeasuredOrYoutubeClaims()
                pressBack()
                assertEquals("A manual no-success report must not promote the draft", baselineLabel, readActiveLabel(scenario))
                assertEquals("Manual no-success must preserve persisted last-good argv", baselineArguments, readLastGoodArguments(context))
                assertTrue("Manual no-success must restore the prior SOCKS runtime", awaitSocks5Greeting())

                // Exercise recovery when there was no Proxy before the candidate. Runtime
                // argv must describe the stopped engine, not retain the temporary candidate.
                onView(withId(R.id.stop_proxy_button)).perform(click())
                assertTrue("The baseline Proxy must stop before a stopped-state candidate", awaitSocks5Stopped(scenario))
                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                onView(withContentDescription("Проверить кандидата")).perform(scrollTo(), click())
                assertTrue("A candidate may be tested with the prior Proxy stopped", awaitVisibleSemantic("Временно запущен кандидат"))
                onView(withContentDescription("Отменить тест кандидата")).perform(scrollTo(), click())
                assertTrue("Stopped-state recovery must finish before dismissing the candidate", awaitVisibleSemantic("Предыдущая конфигурация восстановлена", 12_000))
                assertTrue("Stopped-state recovery must leave the SOCKS listener closed", awaitListenerClosed())
                assertFalse(
                    "Stopped-state recovery must clear temporary runtime argv",
                    context.getSharedPreferences("byedpi.configuration", Context.MODE_PRIVATE)
                        .contains("runtime_arguments_json"),
                )
            } finally {
                // Cleanup is deliberately independent of the candidate/settings UI path.
                runCatching {
                    scenario.onActivity { activity ->
                        ByedpiEngineClient.stop(activity, ResultReceiver(null))
                    }
                }
            }
        }
        assertTrue("TEST-I02-3.2 must leave the Proxy listener stopped", awaitListenerClosed())
    }

    private fun reportCandidateOutcome(
        startAction: String,
        outcomeAction: String,
        expectedReportedState: String,
    ) {
        onView(withContentDescription(startAction)).perform(scrollTo(), click())
        assertTrue(
            "Candidate must be reported as temporarily active before the user responds",
            awaitVisibleSemantic("Временно запущен кандидат"),
        )
        onView(withContentDescription(outcomeAction)).perform(scrollTo(), click())
        assertTrue(
            "Outcome must remain explicitly user-reported",
            awaitVisibleSemantic(expectedReportedState),
        )
    }

    private fun assertNoMeasuredOrYoutubeClaims() {
        val visibleSemantics = readVisibleSemantics().joinToString(" ").lowercase()
        val forbiddenClaims = listOf(
            Regex("измерен\\w*.{0,40}(связ|подключ|доступ|интернет|connectivity|connection)"),
            Regex("(связ|подключ|доступ|интернет|connectivity|connection).{0,40}(измерен|подтвержден|проверен|measured|verified)"),
            Regex("youtube.{0,60}(воспроизвед.{0,20}(работает|подтвержден|успеш)|работает|подтвержден|успеш|verified|confirmed|works|success|succeed)"),
            Regex("(воспроизвед.{0,20}(работает|подтвержден|успеш)|playback.{0,20}(verified|confirmed|works|success|succeed)).{0,40}youtube"),
        )
        assertFalse(
            "Manual confirmation must not claim measured connectivity or YouTube playback: $visibleSemantics",
            forbiddenClaims.any { it.containsMatchIn(visibleSemantics) },
        )
        assertTrue("The result must identify the outcome as user-reported", "пользователь сообщил" in visibleSemantics)
    }

    private fun awaitVisibleSemantic(expected: String, timeoutMs: Long = 8_000): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (expected in readVisibleSemantics()) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun readVisibleSemantics(): List<String> {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        return device.findObjects(By.pkg("io.github.firstagentdev.byezapret")).flatMap { node ->
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
        }
    }

    private fun awaitSocks5Stopped(scenario: ActivityScenario<MainActivity>, timeoutMs: Long = 5_000): Boolean {
        val expected = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.proxy_stopped)
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = activity.findViewById<TextView>(R.id.proxy_status).text.toString()
            }
            if (current == expected && isListenerClosed()) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitSocks5Greeting(timeoutMs: Long = 5_000): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress("127.0.0.1", 1080), 200)
                    socket.soTimeout = 200
                    socket.getOutputStream().write(byteArrayOf(5, 1, 0))
                    socket.getOutputStream().flush()
                    return socket.getInputStream().read() == 5 && socket.getInputStream().read() == 0
                }
            } catch (_: IOException) {
                Thread.sleep(50)
            }
        }
        return false
    }

    private fun awaitListenerClosed(timeoutMs: Long = 5_000): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (isListenerClosed()) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitActiveLabel(scenario: ActivityScenario<MainActivity>, expected: String): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            if (expected in readActiveLabel(scenario)) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun readActiveLabel(scenario: ActivityScenario<MainActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            result = activity.findViewById<TextView>(R.id.strategy_preview_label).text.toString()
        }
        return result
    }

    /** UX-L3: применение — тап по первой строке списка (вместо кнопки импорта). */
    /** UX-R3: hostlist-поле свёрнуто — раскрываем по тапу на заголовок (идемпотентно). */
    private fun expandHostlist(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            val field = activity.findViewById<android.view.View>(R.id.hostlist_input)
            if (field.visibility != android.view.View.VISIBLE) {
                activity.findViewById<TextView>(R.id.hostlist_section_header).performClick()
            }
        }
    }

    private fun tapFirstStrategy(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { activity ->
            val container = activity.findViewById<LinearLayout>(R.id.settings_strategy_list)
            (container.getChildAt(0) as TextView).performClick()
        }
    }

    private fun readPoolStatus(scenario: ActivityScenario<MainActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            result = activity.findViewById<TextView>(R.id.strategy_pool_status).text.toString()
        }
        return result
    }

    private fun readValidationError(scenario: ActivityScenario<MainActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            result = activity.findViewById<TextView>(R.id.validation_error).text.toString()
        }
        return result
    }

    private fun readLastGoodArguments(context: Context): Set<String> =
        readPersistedSessionArgv(context).toSet()

    /**
     * The persisted last-good baseline is the session state (STEP-I05-3.1(d)): the legacy
     * last_good_* keys are removed on every successful write and cannot answer this anymore.
     */
    private fun readPersistedSessionArgv(context: Context): List<String> {
        val preferences = context.getSharedPreferences("byedpi.configuration", Context.MODE_PRIVATE)
        val loaded = SessionStateStore.decode(preferences.getString(SessionStateStore.KEY_SESSION_STATE_JSON, null))
        val state = (loaded as? SessionLoadResult.Valid)?.state ?: return emptyList()
        val materialized = SessionStateStore.materialize(state, ByedpiEngineClient.neutralDefaultArguments())
        return (materialized as? SessionMaterializeResult.Materialized)?.argv ?: emptyList()
    }

    private fun isListenerClosed(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 1080), 150) }
        false
    } catch (_: IOException) {
        true
    }
}
