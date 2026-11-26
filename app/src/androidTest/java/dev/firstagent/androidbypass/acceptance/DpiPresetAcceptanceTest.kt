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
import org.hamcrest.Matchers.allOf
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiPresetAcceptanceTest {
    @Test
    fun importBoundedCommunityLineAndShowTypedGroups() {
        ActivityScenario.launch(MainActivity::class.java).use {
            submit(DpiPresetFixtures.BOUNDED_GROUPED_CLI)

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
            onView(withId(R.id.active_strategy_label))
                .check(matches(withText(R.string.active_strategy_default)))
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
    fun rejectIpSetAndUnknownFlagsWithoutChangingActivePreset() {
        ActivityScenario.launch(MainActivity::class.java).use {
            submit(DpiPresetFixtures.ORDERED_CLI)
            onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                assertTrue("Typed preview label was not found", noViewFoundException == null)
                val summary = (view as TextView).text.toString()
                val firstSplit = summary.indexOf("split(offset=3")
                val secondSplit = summary.indexOf("split(offset=8")
                assertTrue("Repeated split operations must keep their order", firstSplit >= 0 && secondSplit > firstSplit)
            }
            onView(withId(R.id.active_strategy_label))
                .check(matches(withText(R.string.active_strategy_default)))

            listOf(DpiPresetFixtures.FORBIDDEN_IPSET_CLI, "-s3 --unknown-option").forEach { invalidLine ->
                submit(invalidLine)
                onView(withId(R.id.validation_error))
                    .check(matches(withText(containsString("отклонена"))))
                onView(withId(R.id.active_strategy_label))
                    .check(matches(withText(R.string.active_strategy_default)))
                onView(withId(R.id.strategy_preview_label)).check { view, noViewFoundException ->
                    assertTrue("Rejected input must preserve the previous preview", noViewFoundException == null)
                    val summary = (view as TextView).text.toString()
                    assertTrue(summary.contains("split(offset=3") && summary.contains("split(offset=8"))
                }
                assertTrue("Rejected preview must not start the listener", isListenerClosed())
            }
        }
    }

    private fun submit(cliLine: String) {
        onView(withId(R.id.strategy_json_input))
            .perform(replaceText(cliLine), closeSoftKeyboard())
        onView(withId(R.id.import_strategy_button)).perform(click())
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
