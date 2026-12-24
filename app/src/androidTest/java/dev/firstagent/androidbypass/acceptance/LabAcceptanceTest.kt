package dev.firstagent.androidbypass.acceptance

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.CheckState
import io.github.firstagentdev.byezapret.ConnectionJournal
import io.github.firstagentdev.byezapret.DiagnosticsActivity
import io.github.firstagentdev.byezapret.DomainSetDefaults
import io.github.firstagentdev.byezapret.DomainSetSaveResult
import io.github.firstagentdev.byezapret.DomainSetStore
import io.github.firstagentdev.byezapret.FileDomainSetPersistence
import io.github.firstagentdev.byezapret.R
import io.github.firstagentdev.byezapret.labJournalDirectory
import io.github.firstagentdev.byezapret.strategyChecks
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * CT-I07-3.2 (INV11): what only Android can show. The button starts the check in the `:lab` process, real
 * ByeDPI copies in it reach YouTube, and the second press ends both the check and the process.
 */
@RunWith(AndroidJUnit4::class)
class LabAcceptanceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    /** TEST-I07-3.2-A. */
    @Test
    fun theCheckRunsInItsOwnProcessAndLeavesWithIt() {
        val domains = File(context.filesDir, "domain-sets.json")
        val before = domains.takeIf(File::exists)?.readBytes()
        val youtube = DomainSetDefaults.groups().map { it.copy(enabled = it.id == "youtube") }
        val saved = DomainSetStore(FileDomainSetPersistence(domains)).save(DomainSetStore.selectionOf(youtube))
        assertTrue("$saved", saved is DomainSetSaveResult.Saved)
        ConnectionJournal.clear(context.labJournalDirectory())
        try {
            ActivityScenario.launch(DiagnosticsActivity::class.java).use {
                onView(withId(R.id.diagnostics_check_button)).perform(scrollTo(), click())
                val answered = within(ANSWER_MS) { journal().any { "\"outcome\":\"ok\"" in it && "\"origin\":\"lab\"" in it } }
                Log.i("LabAcceptance", "status=${context.strategyChecks().read().status}")
                journal().forEach { Log.i("LabAcceptance", it) }
                assertTrue("a strategy must get an answer from YouTube: ${journal()}", answered)
                assertTrue("the check has a process of its own", labIsAlive())
                assertEquals(CheckState.RUNNING, context.strategyChecks().read().status?.state)

                onView(withId(R.id.diagnostics_check_button)).check(matches(withText(R.string.lab_stop))).perform(scrollTo(), click())
                assertTrue("the process leaves with the check", within(STOP_MS) { !labIsAlive() })
                assertEquals(CheckState.STOPPED, context.strategyChecks().read().status?.state)
            }
        } finally {
            if (before == null) domains.delete() else domains.writeBytes(before)
        }
    }

    private fun journal(): List<String> = ConnectionJournal.read(context.labJournalDirectory())

    private fun labIsAlive(): Boolean = context.getSystemService(ActivityManager::class.java)
        .runningAppProcesses.orEmpty().any { it.processName == "${context.packageName}:lab" }

    private fun within(limitMs: Long, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + limitMs * 1_000_000
        while (System.nanoTime() < deadline) {
            if (condition()) return true
            Thread.sleep(250)
        }
        return condition()
    }

    private companion object {
        const val ANSWER_MS = 90_000L
        const val STOP_MS = 10_000L
    }
}
