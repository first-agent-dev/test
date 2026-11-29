package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.os.ResultReceiver
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.hamcrest.Matchers.not
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiRecoveryAcceptanceTest {
    /** CT-I02-S3.2 / TEST-I02-3.3 / INV5 + Q34/Q35. */
    @Test
    fun restorePriorStateOnEveryTerminalPath() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        var scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val baseline = startBaselineProxy(scenario, context)
            openSettingsAndEnterDraft()

            // Manual success and no-success are both reports only; TEST-I02-3.2 also
            // asserts their wording and absence of measurement/playback claims.
            startCandidate()
            assertTrue("Candidate must reach its temporary state", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(click())
            assertRestored(scenario, context, baseline)

            openSettingsAndEnterDraft()
            startCandidate()
            assertTrue("Candidate must be active before cancellation", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Отменить тест кандидата")).perform(click())
            assertTrue("Cancellation must be recorded before recovery completes", awaitText("Проверка отменена"))
            assertRestored(scenario, context, baseline)

            openSettingsAndEnterDraft()
            setFault(context, FAULT_CANDIDATE_START)
            startCandidate()
            assertTrue("Candidate-start failure must remain truthful", awaitText("Кандидат не запущен"))
            assertRestored(scenario, context, baseline)
            clearFaults(context)

            openSettingsAndEnterDraft()
            setCandidateWindow(context, 700)
            startCandidate()
            assertTrue("The configured test deadline must end the candidate", awaitText("Время проверки истекло", 8_000))
            assertRestored(scenario, context, baseline)
            clearFaults(context)

            // Simulate abrupt app-process death while a candidate is temporarily active.
            openSettingsAndEnterDraft()
            setCandidateWindow(context, 60_000)
            startCandidate()
            assertTrue("Process-recreation case requires a live temporary candidate", awaitText("Временно запущен кандидат"))
            UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
                .executeShellCommand("am force-stop ${context.packageName}")
            runCatching { scenario.close() }
            scenario = ActivityScenario.launch(MainActivity::class.java)
            assertRestored(
                scenario,
                context,
                baseline,
                terminalMarker = "Кандидат восстановлен после перезапуска",
            )
            clearFaults(context)

            // Recovery failure remains actionable and retains the snapshot for a safe retry.
            openSettingsAndEnterDraft()
            setFault(context, FAULT_RECOVERY_START)
            startCandidate()
            assertTrue("Recovery-failure case requires a live candidate", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(click())
            assertTrue("Failed recovery must be surfaced, not reported as restored", awaitText("Не удалось восстановить предыдущую конфигурацию"))
            assertTrue("Recovery failure must expose an explicit retry", awaitText("Повторить восстановление"))
            clearFaults(context)
            onView(withContentDescription("Повторить восстановление")).perform(click())
            assertRestored(scenario, context, baseline)
        } finally {
            clearFaults(context)
            runCatching {
                scenario.onActivity { activity ->
                    ByedpiEngineClient.stop(activity, ResultReceiver(null))
                }
            }
            runCatching { scenario.close() }
        }
        assertTrue("Acceptance cleanup must release the Proxy listener", awaitListenerClosed())
    }

    /** CT-I02-S3.2 / TEST-I02-3.4 / INV5 + Q35. */
    @Test
    fun blockNextCandidateUntilRecoveryCompletes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                val baseline = startBaselineProxy(scenario, context)
                openSettingsAndEnterDraft()
                setFault(context, FAULT_HOLD_RECOVERY)
                startCandidate()
                assertTrue("Candidate must reach the active phase", awaitText("Временно запущен кандидат"))
                onView(withContentDescription("Проверить кандидата")).check(matches(not(isEnabled())))
                onView(withId(R.id.strategy_json_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.hostlist_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.import_strategy_button)).check(matches(not(isEnabled())))
                onView(withContentDescription("Я проверил: сработало")).perform(click())
                assertTrue("Recovery hold must expose the in-progress phase", awaitText("Восстановление предыдущей конфигурации"))

                onView(withContentDescription("Проверить кандидата")).check(matches(not(isEnabled())))
                onView(withId(R.id.strategy_json_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.hostlist_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.import_strategy_button)).check(matches(not(isEnabled())))
                assertTrue("The temporary candidate must no longer be active during recovery", !awaitText("Временно запущен кандидат", 300))

                clearFaults(context)
                onView(withContentDescription("Повторить восстановление")).perform(click())
                assertRestored(scenario, context, baseline)
            } finally {
                clearFaults(context)
                runCatching {
                    scenario.onActivity { activity ->
                        ByedpiEngineClient.stop(activity, ResultReceiver(null))
                    }
                }
            }
        }
        assertTrue("Acceptance cleanup must release the Proxy listener", awaitListenerClosed())
    }

    private fun startBaselineProxy(scenario: ActivityScenario<MainActivity>, context: Context): Baseline {
        openSettingsAndEnterDraft()
        onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 2"), closeSoftKeyboard())
        onView(withId(R.id.hostlist_input)).perform(replaceText("baseline.example"), closeSoftKeyboard())
        onView(withId(R.id.import_strategy_button)).perform(click())
        assertTrue("Baseline configuration must become explicit last-good", awaitActiveLabel(scenario, "hostlist 1 domain(s)"))
        pressBack()
        val baseline = Baseline(
            activeLabel = readActiveLabel(scenario),
            persistedArguments = readLastGoodArguments(context),
        )
        assertTrue("A last-good configuration must be persisted before candidate testing", baseline.persistedArguments.isNotEmpty())
        onView(withId(R.id.start_proxy_button)).perform(click())
        assertTrue("Baseline Proxy must complete a loopback SOCKS5 greeting", awaitSocks5Greeting())
        assertTrue("Baseline Proxy must report READY", awaitText("готов"))
        return baseline
    }

    private fun openSettingsAndEnterDraft() {
        onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
        onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 3"), closeSoftKeyboard())
        onView(withId(R.id.hostlist_input)).perform(replaceText("example.com"), closeSoftKeyboard())
    }

    private fun startCandidate() {
        onView(withContentDescription("Проверить кандидата")).perform(click())
    }

    private fun assertRestored(
        scenario: ActivityScenario<MainActivity>,
        context: Context,
        baseline: Baseline,
        terminalMarker: String = "Предыдущая конфигурация восстановлена",
    ) {
        assertTrue(
            "Every terminal path must reach a positive recovery-complete state before cleanup/exit",
            awaitText(terminalMarker, 12_000),
        )
        // Recovery returns to the main contour screen; the user can reopen settings afterward.
        pressBack()
        assertEquals("Every terminal path must retain the persisted last-good label", baseline.activeLabel, readActiveLabel(scenario))
        assertEquals(
            "Every terminal path, including process death, must preserve the stored last-good arguments",
            baseline.persistedArguments,
            readLastGoodArguments(context),
        )
        assertTrue("Every running-baseline terminal path must restore the prior SOCKS listener", awaitSocks5Greeting())
        assertTrue("Recovery must finish in a truthful READY state", awaitText("готов"))
    }

    private fun awaitText(expected: String, timeoutMs: Long = 8_000): Boolean {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            if (device.findObjects(By.pkg("io.github.firstagentdev.byezapret")).any { node ->
                    node.text?.contains(expected, ignoreCase = true) == true ||
                        node.contentDescription?.contains(expected, ignoreCase = true) == true
                }
            ) return true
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

    private fun readLastGoodArguments(context: Context): Set<String> {
        return context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getStringSet(KEY_LAST_GOOD_ARGUMENTS, mutableSetOf())
            .orEmpty()
            .toSet()
    }

    private fun readActiveLabel(scenario: ActivityScenario<MainActivity>): String {
        var result = ""
        scenario.onActivity { activity ->
            result = activity.findViewById<TextView>(R.id.active_strategy_label).text.toString()
        }
        return result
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
            if (tryConnect()) return false
            Thread.sleep(50)
        }
        return true
    }

    private fun tryConnect(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 1080), 150) }
        true
    } catch (_: IOException) {
        false
    }

    private fun clearFaults(context: Context) {
        context.getSharedPreferences(TEST_SEAM_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun setFault(context: Context, fault: String) {
        context.getSharedPreferences(TEST_SEAM_PREFS, Context.MODE_PRIVATE).edit().putString(KEY_FAULT, fault).commit()
    }

    private fun setCandidateWindow(context: Context, milliseconds: Long) {
        context.getSharedPreferences(TEST_SEAM_PREFS, Context.MODE_PRIVATE).edit()
            .putLong(KEY_CANDIDATE_WINDOW_MS, milliseconds)
            .commit()
    }

    private data class Baseline(
        val activeLabel: String,
        val persistedArguments: Set<String>,
    )

    private companion object {
        const val CONFIG_PREFS = "byedpi.configuration"
        const val KEY_LAST_GOOD_ARGUMENTS = "last_good_arguments"
        const val TEST_SEAM_PREFS = "byedpi.candidate.test"
        const val KEY_FAULT = "fault"
        const val KEY_CANDIDATE_WINDOW_MS = "candidate_window_ms"
        const val FAULT_CANDIDATE_START = "candidate-start"
        const val FAULT_RECOVERY_START = "recovery-start"
        const val FAULT_HOLD_RECOVERY = "hold-recovery"
    }
}
