package dev.firstagent.androidbypass.acceptance

import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiDataAcceptanceTest {
    @Test
    fun composeDomainsAndRejectUnsupportedEntries() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withId(R.id.strategy_json_input)).perform(replaceText("-s 3"), closeSoftKeyboard())
            onView(withId(R.id.hostlist_input)).perform(
                replaceText("Example.COM\nBÜCHER.example\nexample.com"),
                closeSoftKeyboard(),
            )
            onView(withId(R.id.import_strategy_button)).perform(click())
            assertTrue("Native validation must accept the typed domain composition", awaitActiveLabel(scenario, "hostlist 2 domain(s)"))
            onView(withId(R.id.active_strategy_label)).check(matches(withText(containsString("hostlist 2 domain(s)"))))

            val priorLabel = readActiveLabel(scenario)
            listOf("example.com/24", "192.168.1.1", "https://example.com", "bad_label.example").forEach { invalid ->
                onView(withId(R.id.hostlist_input)).perform(replaceText(invalid), closeSoftKeyboard())
                onView(withId(R.id.import_strategy_button)).perform(click())
                onView(withId(R.id.validation_error)).check(matches(withText(containsString("Некорректный домен"))))
                assertTrue("Rejected hostlist must not replace the last-good configuration", readActiveLabel(scenario) == priorLabel)
            }
            assertTrue("Import preview must not start the engine listener", isListenerClosed())
        }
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
            result = activity.findViewById<TextView>(R.id.active_strategy_label).text.toString()
        }
        return result
    }

    private fun isListenerClosed(): Boolean = try {
        Socket().use { it.connect(InetSocketAddress("127.0.0.1", 1080), 150) }
        false
    } catch (_: IOException) {
        true
    }
}
