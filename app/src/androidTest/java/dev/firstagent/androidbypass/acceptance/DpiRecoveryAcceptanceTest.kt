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
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.isEnabled
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.json.JSONArray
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
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val baseline = startBaselineProxy(scenario, context)
            openSettingsAndEnterDraft()

            // Manual success and no-success are both reports only; TEST-I02-3.2 also
            // asserts their wording and absence of measurement/playback claims.
            startCandidate()
            assertTrue("Candidate must reach its temporary state", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(scrollTo(), click())
            assertRestored(scenario, context, baseline)

            openSettingsAndEnterDraft()
            startCandidate()
            assertTrue("Candidate must be active before cancellation", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Отменить тест кандидата")).perform(scrollTo(), click())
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

            // Recovery failure remains actionable and retains the snapshot for a safe retry.
            openSettingsAndEnterDraft()
            setFault(context, FAULT_RECOVERY_START)
            startCandidate()
            assertTrue("Recovery-failure case requires a live candidate", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(scrollTo(), click())
            assertTrue("Failed recovery must be surfaced, not reported as restored", awaitText("Не удалось восстановить предыдущую конфигурацию"))
            assertRetryRecoveryActionAvailable()
            clearFaults(context)
            onView(withContentDescription("Повторить восстановление")).perform(scrollTo(), click())
            assertRestored(scenario, context, baseline)

            // A restored runtime is not fully terminal until its recovery journal is cleared.
            openSettingsAndEnterDraft()
            setFault(context, FAULT_JOURNAL_CLEAR)
            startCandidate()
            assertTrue("Journal-clear case requires a live candidate", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(scrollTo(), click())
            assertTrue("Journal-clear failure must remain visible and actionable", awaitText("не удалось очистить журнал"))
            assertRetryRecoveryActionAvailable()
            clearFaults(context)
            onView(withContentDescription("Повторить восстановление")).perform(scrollTo(), click())
            assertRestored(scenario, context, baseline)

            // A previously stopped Proxy must remain stopped after candidate recovery;
            // stale candidate argv must not survive as the persisted runtime marker.
            onView(withId(R.id.stop_proxy_button)).perform(scrollTo(), click())
            assertTrue(
                "Stopped-baseline setup must reach the user-visible stopped state",
                awaitText(context.getString(R.string.proxy_stopped)),
            )
            assertTrue("Stopped-baseline setup must clear runtime argv", awaitEmptyRuntimeArguments(context))
            assertTrue("Stopped-baseline setup must release the Proxy listener", awaitListenerClosed())
            openSettingsAndEnterDraft()
            startCandidate()
            assertTrue("Stopped-baseline candidate must start", awaitText("Временно запущен кандидат"))
            onView(withContentDescription("Я проверил: сработало")).perform(scrollTo(), click())
            assertTrue("Stopped-baseline candidate recovery must complete", awaitText("Предыдущая конфигурация восстановлена"))
            pressBack()
            assertEquals("Stopped-baseline recovery must retain last-good label", baseline.activeLabel, readActiveLabel(scenario))
            assertEquals("Stopped-baseline recovery must retain last-good arguments", baseline.persistedArguments, readLastGoodArguments(context))
            assertTrue("Stopped-baseline recovery must clear the candidate runtime marker", readRuntimeArguments(context).isEmpty())
            assertEquals(
                "Stopped-baseline recovery must leave Proxy stopped",
                context.getString(R.string.proxy_stopped),
                readViewText(scenario, R.id.proxy_status),
            )
            assertTrue("Stopped-baseline recovery must leave listener closed", awaitListenerClosed())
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

    /** CT-I02-S3.2 / TEST-I02-3.5 / INV5 + Q35. Run in its own instrumentation invocation. */
    @Test
    fun prepareInterruptedCandidateForProcessDeath() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        var prepared = false
        try {
            val baseline = startBaselineProxy(scenario, context)
            openSettingsAndEnterDraft()
            onView(withId(R.id.candidate_window_seconds)).perform(replaceText("300"), closeSoftKeyboard())
            onView(withId(R.id.recovery_target_seconds)).perform(replaceText("33"), closeSoftKeyboard())
            setCandidateWindow(context, 300_000L)
            startCandidate()
            assertTrue("Process-death preparation must reach a running candidate", awaitText("Временно запущен кандидат"))
            assertTrue("The temporary candidate must answer a real SOCKS5 greeting before interruption", awaitSocks5Greeting())

            val journal = context.getSharedPreferences(CANDIDATE_PREFS, Context.MODE_PRIVATE)
            assertTrue(
                "The durable recovery journal must be committed before host-side process interruption",
                journal.getBoolean(KEY_JOURNAL_ACTIVE, false),
            )
            assertTrue(
                "Process-death recovery must remember that the prior Proxy was running",
                journal.getBoolean(KEY_RECOVERY_WAS_RUNNING, false),
            )
            assertEquals(
                "The journal must snapshot the exact running baseline argv",
                baseline.runtimeArguments,
                decodeArguments(journal.getString(KEY_RECOVERY_ARGUMENTS_JSON, null)),
            )

            // Keep this Activity alive until the separate host runner force-stops the target
            // package after this instrumentation invocation has exited. Calling force-stop here
            // would also SIGKILL AndroidJUnitRunner, which runs in the target app process.
            retainedInterruptedScenario = scenario
            prepared = true
        } finally {
            if (!prepared) {
                clearFaults(context)
                runCatching {
                    scenario.onActivity { activity ->
                        ByedpiEngineClient.stop(activity, ResultReceiver(null))
                    }
                }
                runCatching { scenario.close() }
            }
        }
    }

    /** CT-I02-S3.2 / TEST-I02-3.6 / INV5 + Q35. Run after the host has force-stopped the app. */
    @Test
    fun restoreInterruptedCandidateAfterProcessDeath() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        val expectedBaseline = Baseline(
            activeLabel = "split(offset=4) · hostlist 1 domain(s)",
            persistedArguments = EXPECTED_LAST_GOOD_ARGV.toSet(),
            runtimeArguments = EXPECTED_RUNNING_BASELINE_ARGV,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                onView(withId(R.id.candidate_window_seconds)).check(matches(withText("300")))
                onView(withId(R.id.recovery_target_seconds)).check(matches(withText("33")))
                assertRestored(
                    scenario,
                    context,
                    expectedBaseline,
                    terminalMarker = "Кандидат восстановлен после перезапуска",
                )
                assertEquals(
                    "Process-death recovery must retain the exact ordered last-good argv",
                    EXPECTED_LAST_GOOD_ARGV,
                    readPersistedLastGoodArgv(context)?.let(::decodeArguments),
                )
                assertTrue(
                    "Successful recovery must clear the interrupted-candidate journal",
                    !context.getSharedPreferences(CANDIDATE_PREFS, Context.MODE_PRIVATE)
                        .getBoolean(KEY_JOURNAL_ACTIVE, false),
                )
            } finally {
                clearFaults(context)
                runCatching {
                    scenario.onActivity { activity ->
                        ByedpiEngineClient.stop(activity, ResultReceiver(null))
                    }
                }
            }
        }
        assertTrue("Process-death recovery cleanup must release the Proxy listener", awaitListenerClosed())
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
                onView(withId(R.id.recovery_target_seconds)).perform(replaceText("1"), closeSoftKeyboard())
                setFault(context, FAULT_HOLD_RECOVERY)
                startCandidate()
                assertTrue("Candidate must reach the active phase", awaitText("Временно запущен кандидат"))
                onView(withContentDescription("Проверить кандидата")).check(matches(not(isEnabled())))
                onView(withId(R.id.strategy_json_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.hostlist_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.import_strategy_button)).check(matches(not(isEnabled())))
                onView(withContentDescription("Я проверил: сработало")).perform(scrollTo(), click())
                assertTrue("Recovery hold must expose the in-progress phase", awaitText("Восстановление предыдущей конфигурации"))
                assertTrue("Exceeding the recovery target must be visible without aborting recovery", awaitText("целевой срок", 4_000))

                onView(withContentDescription("Проверить кандидата")).check(matches(not(isEnabled())))
                onView(withId(R.id.strategy_json_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.hostlist_input)).check(matches(not(isEnabled())))
                onView(withId(R.id.import_strategy_button)).check(matches(not(isEnabled())))
                assertTrue("The temporary candidate must no longer be active during recovery", !awaitText("Временно запущен кандидат", 300))

                clearFaults(context)
                onView(withContentDescription("Повторить восстановление")).perform(scrollTo(), click())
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

    /**
     * F-01: a real terminal engine callback after READY must end the ACTIVE
     * candidate window immediately — not at the configured window deadline —
     * preserve the terminal outcome in the report, and enter recovery.
     */
    @Test
    fun endActiveCandidateImmediatelyOnTerminalEngineCallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val baseline = startBaselineProxy(scenario, context)
            openSettingsAndEnterDraft()
            // A 300s window proves the terminal branch ends the candidate: the
            // window timer alone cannot fire inside the assertion timeouts below.
            onView(withId(R.id.candidate_window_seconds)).perform(replaceText("300"), closeSoftKeyboard())
            setCandidateWindow(context, 300_000L)
            startCandidate()
            assertTrue("Candidate must reach ACTIVE after a real READY", awaitText("Временно запущен кандидат"))
            assertTrue(
                "Candidate must answer a real SOCKS5 greeting before the terminal callback",
                awaitSocks5Greeting(),
            )

            // Real terminal callback: an out-of-band Stop makes the service push
            // RESULT_STOPPED to the start callback (queryId == null) while the
            // Activity is still in the ACTIVE candidate window.
            scenario.onActivity { activity ->
                ByedpiEngineClient.stop(activity, ResultReceiver(null))
            }

            assertTrue(
                "ACTIVE must end on the terminal callback, not at the 300s window",
                awaitText("Проверка прервана: движок остановился", 8_000),
            )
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
        assertTrue("Terminal-callback cleanup must release the Proxy listener", awaitListenerClosed())
    }

    /**
     * F-02: a damaged recovery journal must fail closed — a held, actionable
     * error after restart, with runtime markers, last-good and the running
     * baseline untouched, and no claim that the baseline had stopped.
     */
    @Test
    fun corruptRecoveryJournalHoldsErrorWithoutMutatingState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        clearFaults(context)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            val baseline = startBaselineProxy(scenario, context)
            // Damaged snapshot: the journal claims a running baseline while the
            // argv field is unparsable — the reader must not default to "stopped".
            context.getSharedPreferences(CANDIDATE_PREFS, Context.MODE_PRIVATE).edit()
                .putBoolean(KEY_JOURNAL_ACTIVE, true)
                .putString(KEY_JOURNAL_PHASE, "recovering")
                .putString(KEY_RECOVERY_ARGUMENTS_JSON, "{corrupt")
                .putBoolean(KEY_RECOVERY_WAS_RUNNING, true)
                .putString(KEY_CANDIDATE_ARGUMENTS_JSON, "[]")
                .commit()
            scenario.recreate()
            assertTrue(
                "A corrupt journal must surface a held error after restart",
                awaitText("Журнал восстановления повреждён", 8_000),
            )
            onView(withId(R.id.retry_recovery_button)).perform(scrollTo()).check(matches(isDisplayed()))
            assertEquals(
                "Runtime markers must survive a corrupt journal",
                baseline.runtimeArguments,
                readRuntimeArguments(context),
            )
            assertEquals(
                "Last-good must survive a corrupt journal",
                baseline.persistedArguments,
                readLastGoodArguments(context),
            )
            assertTrue(
                "The running baseline must not be reported as stopped",
                awaitSocks5Greeting(),
            )
        } finally {
            clearFaults(context)
            context.getSharedPreferences(CANDIDATE_PREFS, Context.MODE_PRIVATE).edit().clear().commit()
            runCatching {
                scenario.onActivity { activity ->
                    ByedpiEngineClient.stop(activity, ResultReceiver(null))
                }
            }
            runCatching { scenario.close() }
        }
        assertTrue("Corrupt-journal cleanup must release the Proxy listener", awaitListenerClosed())
    }

    private fun startBaselineProxy(scenario: ActivityScenario<MainActivity>, context: Context): Baseline {
        openSettingsAndEnterDraft()
        onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 2"), closeSoftKeyboard())
        onView(withId(R.id.hostlist_input)).perform(replaceText("baseline.example"), closeSoftKeyboard())
        onView(withId(R.id.import_strategy_button)).perform(scrollTo(), click())
        val baselineLabel = "split(offset=2) · hostlist 1 domain(s)"
        assertTrue(
            "The unique baseline Import must finish before its state is captured",
            awaitActiveLabel(scenario, baselineLabel),
        )
        val initialLastGood = readLastGoodArguments(context)
        val initialLastGoodArgv = readPersistedLastGoodArgv(context)
        assertTrue(
            "The persisted last-good argv must be the requested baseline, not a prior run's config: $initialLastGood",
            "--split" in initialLastGood && "2" in initialLastGood && ":baseline.example" in initialLastGood,
        )
        assertEquals(
            "The ordered persisted argv must be the requested baseline",
            EXPECTED_RUNNING_BASELINE_ARGV,
            initialLastGoodArgv?.let(::decodeArguments),
        )
        pressBack()
        onView(withId(R.id.start_proxy_button)).perform(click())
        assertTrue("Baseline Proxy must complete a loopback SOCKS5 greeting", awaitSocks5Greeting())
        assertTrue("Baseline Proxy must report READY", awaitText("готов"))
        val runningArguments = readRuntimeArguments(context)
        assertTrue("The actual running argv snapshot must be durable", runningArguments.isNotEmpty())

        // Explicit Import can change last-good without silently replacing the already-running Proxy.
        onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
        onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 4"), closeSoftKeyboard())
        onView(withId(R.id.hostlist_input)).perform(replaceText("next-start.example"), closeSoftKeyboard())
        onView(withId(R.id.import_strategy_button)).perform(scrollTo(), click())
        val lastGoodChanged = awaitLastGoodArgvChange(context, initialLastGoodArgv)
        val importedArgvJson = readPersistedLastGoodArgv(context)
        assertTrue(
            "Explicit Import must replace the ordered persisted last-good argv; " +
                "previousArgv=$initialLastGoodArgv currentSet=${readLastGoodArguments(context)} " +
                "currentArgvJson=$importedArgvJson " +
                "activeLabel=${readViewText(scenario, R.id.active_strategy_label)} " +
                "preview=${readViewText(scenario, R.id.strategy_preview_label)} " +
                "validation=${readViewText(scenario, R.id.validation_error)}",
            lastGoodChanged && importedArgvJson != initialLastGoodArgv,
        )
        val expectedNextStartArgv = listOf(
            "--hosts", ":next-start.example", "--split", "4", "--ip", "127.0.0.1", "--port", "1080",
        )
        assertEquals(
            "Explicit Import must persist the exact validated argv in order",
            expectedNextStartArgv,
            importedArgvJson?.let(::decodeArguments),
        )
        val baseline = Baseline(
            activeLabel = readActiveLabel(scenario),
            persistedArguments = readLastGoodArguments(context),
            runtimeArguments = runningArguments,
        )
        assertTrue("The persisted last-good must be stored", baseline.persistedArguments.isNotEmpty())
        assertTrue(
            "Runtime and last-good snapshots must be tracked independently",
            baseline.runtimeArguments.toSet() != baseline.persistedArguments,
        )
        assertEquals("Import must not replace the actual running argv", runningArguments, readRuntimeArguments(context))
        pressBack()
        assertTrue("Importing another last-good must not interrupt the running Proxy", awaitSocks5Greeting())
        return baseline
    }

    private fun openSettingsAndEnterDraft() {
        onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
        onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 3"), closeSoftKeyboard())
        onView(withId(R.id.hostlist_input)).perform(replaceText("example.com"), closeSoftKeyboard())
    }

    private fun startCandidate() {
        onView(withContentDescription("Проверить кандидата")).perform(scrollTo(), click())
    }

    private fun assertRestored(
        scenario: ActivityScenario<MainActivity>,
        context: Context,
        baseline: Baseline,
        terminalMarker: String = "Предыдущая конфигурация восстановлена",
    ) {
        assertTrue(
            "Every terminal path must reach a positive recovery-complete state before cleanup/exit",
            awaitText("Предыдущая конфигурация восстановлена", 12_000),
        )
        if (terminalMarker != "Предыдущая конфигурация восстановлена") {
            assertTrue("Interrupted-candidate recovery must report its restart outcome", awaitText(terminalMarker, 4_000))
        }
        // Recovery returns to the main contour screen; the user can reopen settings afterward.
        pressBack()
        assertEquals("Every terminal path must retain the persisted last-good label", baseline.activeLabel, readActiveLabel(scenario))
        assertEquals(
            "Every terminal path, including process death, must preserve the stored last-good arguments",
            baseline.persistedArguments,
            readLastGoodArguments(context),
        )
        assertEquals(
            "Recovery must restore the actual pre-candidate runtime argv, not merely current last-good",
            baseline.runtimeArguments,
            readRuntimeArguments(context),
        )
        assertTrue("Every running-baseline terminal path must restore the prior SOCKS listener", awaitSocks5Greeting())
        assertTrue("Recovery must finish in a truthful READY state", awaitText("готов"))
    }

    private fun assertRetryRecoveryActionAvailable() {
        // Retry is a real View inside the settings ScrollView. Querying it through UiDevice's
        // current accessibility viewport can miss a scrollable child, so scroll it into view
        // and assert the actual action control is displayed before attempting the retry.
        onView(withId(R.id.retry_recovery_button))
            .perform(scrollTo())
            .check(matches(isDisplayed()))
    }

    private fun awaitText(expected: String, timeoutMs: Long = 8_000): Boolean {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            try {
                if (device.findObjects(By.pkg("io.github.firstagentdev.byezapret")).any { node ->
                        node.text?.contains(expected, ignoreCase = true) == true ||
                            node.contentDescription?.contains(expected, ignoreCase = true) == true
                    }
                ) return true
            } catch (_: StaleObjectException) {
                // The accessibility hierarchy may be replaced between query and text access.
                // Re-query on the next bounded poll; unrelated failures still escape.
            }
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitLastGoodArgvChange(context: Context, previous: String?): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            if (readPersistedLastGoodArgv(context) != previous) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitEmptyRuntimeArguments(context: Context): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            if (readRuntimeArguments(context).isEmpty()) return true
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

    private fun readPersistedLastGoodArgv(context: Context): String? =
        context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_GOOD_ARGV_JSON, null)

    private fun readViewText(scenario: ActivityScenario<MainActivity>, viewId: Int): String {
        var text = "<unavailable>"
        try {
            scenario.onActivity { activity ->
                text = activity.findViewById<TextView>(viewId)?.text?.toString().orEmpty()
            }
        } catch (failure: IllegalStateException) {
            text = "<unavailable:${failure.javaClass.simpleName}>"
        }
        return text
    }

    private fun decodeArguments(encoded: String?): List<String> {
        if (encoded.isNullOrBlank()) return emptyList()
        val values = JSONArray(encoded)
        return List(values.length()) { index -> values.getString(index) }
    }

    private fun readRuntimeArguments(context: Context): List<String> =
        decodeArguments(
            context.getSharedPreferences(CONFIG_PREFS, Context.MODE_PRIVATE)
                .getString(KEY_RUNTIME_ARGUMENTS_JSON, null),
        )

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
        var closedSinceNanos = 0L
        while (System.nanoTime() < deadline) {
            if (tryConnect()) {
                // A stop request is asynchronous: a successful connection during its
                // shutdown window must reset, not permanently fail, the wait.
                closedSinceNanos = 0L
            } else {
                val now = System.nanoTime()
                if (closedSinceNanos == 0L) closedSinceNanos = now
                if (now - closedSinceNanos >= LISTENER_CLOSED_STABILITY_MS * 1_000_000L) return true
            }
            Thread.sleep(50)
        }
        return false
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
        val runtimeArguments: List<String>,
    )

    private companion object {
        @Volatile
        private var retainedInterruptedScenario: ActivityScenario<MainActivity>? = null

        private val EXPECTED_LAST_GOOD_ARGV = listOf(
            "--hosts", ":next-start.example", "--split", "4", "--ip", "127.0.0.1", "--port", "1080",
        )
        private val EXPECTED_RUNNING_BASELINE_ARGV = listOf(
            "--hosts", ":baseline.example", "--split", "2", "--ip", "127.0.0.1", "--port", "1080",
        )

        const val CONFIG_PREFS = "byedpi.configuration"
        const val KEY_LAST_GOOD_ARGUMENTS = "last_good_arguments"
        const val KEY_LAST_GOOD_ARGV_JSON = "last_good_argv_json"
        const val KEY_RUNTIME_ARGUMENTS_JSON = "runtime_arguments_json"
        const val CANDIDATE_PREFS = "byedpi.candidate.journal"
        const val KEY_JOURNAL_ACTIVE = "journal_active"
        const val KEY_JOURNAL_PHASE = "journal_phase"
        const val KEY_RECOVERY_ARGUMENTS_JSON = "recovery_arguments_json"
        const val KEY_RECOVERY_WAS_RUNNING = "recovery_was_running"
        const val KEY_CANDIDATE_ARGUMENTS_JSON = "candidate_arguments_json"
        const val TEST_SEAM_PREFS = "byedpi.candidate.test"
        const val KEY_FAULT = "fault"
        const val KEY_CANDIDATE_WINDOW_MS = "candidate_window_ms"
        const val FAULT_CANDIDATE_START = "candidate-start"
        const val FAULT_RECOVERY_START = "recovery-start"
        const val FAULT_HOLD_RECOVERY = "hold-recovery"
        const val FAULT_JOURNAL_CLEAR = "journal-clear"
        const val LISTENER_CLOSED_STABILITY_MS = 500L
    }
}
