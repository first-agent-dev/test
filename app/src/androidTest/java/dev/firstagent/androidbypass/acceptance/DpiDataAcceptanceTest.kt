package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.os.ResultReceiver
import android.widget.Button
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
import androidx.test.espresso.matcher.ViewMatchers.hasDescendant
import androidx.test.espresso.matcher.ViewMatchers.withParent
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetSaveResult
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.KEY_FEEDBACK_RECORDS_JSON
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.SessionLoadResult
import io.github.firstagentdev.byezapret.SessionMaterializeResult
import io.github.firstagentdev.byezapret.SessionStateStore
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.hamcrest.Matchers.allOf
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
     *
     * The candidate-recovery machinery this test drove was removed in STEP-I05-1.3
     * (user decision `full_now`); the user-reported outcome surface is now the per-group
     * feedback vote (STEP-I05-3.2). Q34 is unchanged: a report is user-reported — the
     * feedback evaluation panel — never measured connectivity or YouTube playback.
     */
    @Test
    fun manualConfirmationDoesNotClaimMeasuredConnectivityOrYoutubePlayback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        // Explicit setup: toggle semantics clear a repeated vote, so stale records from
        // a previous run would break the flow. Wipe only the feedback records — never the
        // pool or session state the baseline Import needs.
        context.getSharedPreferences("byedpi.configuration", Context.MODE_PRIVATE)
            .edit().remove(KEY_FEEDBACK_RECORDS_JSON).commit()
        // C6 setup: the feedback panel renders rows only for ENABLED domain groups and the
        // default selection keeps them all disabled (empty selection = pre-I05 behaviour).
        // Enable YouTube through the product store; the file is restored in finally.
        val domainSetsFile = File(context.filesDir, "domain-sets.json")
        val originalDomainSets = if (domainSetsFile.exists()) domainSetsFile.readBytes() else null
        val domainStore = DomainSetStore(FileDomainSetPersistence(domainSetsFile))
        val enabledGroups = DomainSetDefaults.groups().map { group ->
            if (group.id == "youtube") group.copy(enabled = true) else group
        }
        assertTrue(
            "Setup must persist an enabled domain group for the feedback row",
            domainStore.save(DomainSetStore.selectionOf(enabledGroups)) is DomainSetSaveResult.Saved,
        )
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                expandHostlist(scenario)
                onView(withId(R.id.hostlist_input)).perform(scrollTo(), replaceText("baseline.example"), closeSoftKeyboard())
                tapFirstStrategy(scenario)
                assertTrue(
                    "Explicit baseline selection must stage the typed configuration",
                    awaitActiveLabel(scenario, "hostlist 1 domain(s)"),
                )
                pressBack()
                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue("Baseline Proxy must reach a real SOCKS5 greeting", awaitSocks5Greeting())
                // Review finding (READY-time baseline): capture the comparison baseline
                // only AFTER the selected configuration runs to READY — a stopped
                // selection is staged and last-good commits on READY. An earlier capture
                // recorded the PRIOR configuration's argv and then "voting preserved
                // argv" compared against the wrong run.
                val baselineLabel = readActiveLabel(scenario)
                val baselineArguments = readLastGoodArguments(context)
                assertTrue("Manual reports need a persisted last-good baseline", baselineArguments.isNotEmpty())

                // The user-reported outcome surface. Rows exist only while a run is active,
                // so this also proves the panel reflects the live engine state.
                onView(withId(R.id.feedback_open_button)).perform(scrollTo(), click())
                val group = firstFeedbackGroup(scenario)
                assertTrue("Feedback rows must reflect the active run", group.isNotBlank())
                assertTrue(
                    "The surface must identify the outcome as a user evaluation",
                    readVisibleSemantics().any { "Оценка активной стратегии" in it },
                )
                onView(withId(R.id.feedback_strategy_label))
                    .check(matches(withText(containsString("hostlist 1 domain(s)"))))
                assertEquals("A fresh surface starts with no vote", 0.45f, feedbackVoteAlpha(scenario, group, up = true), 0.01f)

                // Vote "worked" — explicitly user-reported.
                vote(group, up = true)
                assertNoMeasuredOrYoutubeClaims()

                // Re-observe: the vote is persisted truth and survives Activity recreation
                // (STEP-I05-3.2 DoD: votes survive app restart).
                scenario.recreate()
                onView(withId(R.id.feedback_open_button)).perform(scrollTo(), click())
                assertEquals("A confirmed vote must survive Activity recreation", 1f, feedbackVoteAlpha(scenario, group, up = true), 0.01f)

                // Vote "did not work" — the user-reported negative outcome.
                vote(group, up = false)
                assertEquals("A rejected vote must replace the previous one", 1f, feedbackVoteAlpha(scenario, group, up = false), 0.01f)
                assertNoMeasuredOrYoutubeClaims()

                // Reporting must not promote or mutate the active session.
                pressBack()
                assertEquals("Voting must not change the active strategy label", baselineLabel, readActiveLabel(scenario))
                assertEquals("Voting must preserve the persisted last-good argv", baselineArguments, readLastGoodArguments(context))
                assertTrue("Voting must not disturb the running proxy", awaitSocks5Greeting())
            } finally {
                // Cleanup is deliberately independent of the feedback/settings UI path;
                // the domain-set file is restored byte-for-byte so no neighbour inherits
                // the enabled group this test needed for its row.
                runCatching {
                    scenario.onActivity { activity ->
                        ByedpiEngineClient.stop(activity, ResultReceiver(null))
                    }
                }
                runCatching {
                    if (originalDomainSets != null) {
                        domainSetsFile.writeBytes(originalDomainSets)
                    } else {
                        domainSetsFile.delete()
                    }
                }
            }
        }
        assertTrue("TEST-I02-3.2 must leave the Proxy listener stopped", awaitListenerClosed())
    }

    private fun firstFeedbackGroup(scenario: ActivityScenario<MainActivity>): String {
        var name = ""
        scenario.onActivity { activity ->
            val container = activity.findViewById<LinearLayout>(R.id.feedback_rows_container)
            val row = container.getChildAt(0) as? LinearLayout
            val label = row?.getChildAt(0) as? TextView
            name = label?.text?.toString().orEmpty()
        }
        return name
    }

    private fun vote(group: String, up: Boolean) {
        onView(
            allOf(
                withText(if (up) "\ud83d\udc4d" else "\ud83d\udc4e"),
                withParent(hasDescendant(withText(group))),
            ),
        )
            .perform(scrollTo(), click())
    }

    private fun feedbackVoteAlpha(scenario: ActivityScenario<MainActivity>, group: String, up: Boolean): Float {
        var alpha = -1f
        scenario.onActivity { activity ->
            val container = activity.findViewById<LinearLayout>(R.id.feedback_rows_container)
            for (index in 0 until container.childCount) {
                val row = container.getChildAt(index) as? LinearLayout ?: continue
                val label = row.getChildAt(0) as? TextView ?: continue
                if (label.text?.toString() != group) continue
                val button = row.getChildAt(if (up) 1 else 2) as? Button ?: continue
                alpha = button.alpha
            }
        }
        return alpha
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
        // Q34 user-reported identification maps to the feedback evaluation panel —
        // the candidate confirmation copy was removed with the machinery in I05-1.3.
        assertTrue(
            "The result must identify the outcome as user-reported (feedback evaluation panel)",
            "оценка активной стратегии" in visibleSemantics,
        )
    }

    private fun readVisibleSemantics(): List<String> {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        return device.findObjects(By.pkg("io.github.firstagentdev.byezapret")).flatMap { node ->
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString())
        }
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
