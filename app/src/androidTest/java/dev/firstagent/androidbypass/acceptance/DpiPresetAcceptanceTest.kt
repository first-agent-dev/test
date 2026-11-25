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
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiPresetAcceptanceTest {
    @Test
    fun rejectWrongRevisionAndForbiddenFlagsWithoutReplacingLastGood() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.active_strategy_label))
                .check(matches(withText(R.string.active_strategy_default)))

            listOf(
                DpiPresetFixtures.withSchemaVersion(2),
                DpiPresetFixtures.withVersion("0.17.2"),
                DpiPresetFixtures.withUnknownField(),
                DpiPresetFixtures.withRevision("0000000000000000000000000000000000000000"),
                DpiPresetFixtures.FORBIDDEN_PORT,
                DpiPresetFixtures.WRONG_TYPED_OFFSET,
                DpiPresetFixtures.OUT_OF_RANGE_OFFSET,
                DpiPresetFixtures.UNSORTED_SPLITS,
                DpiPresetFixtures.UNSORTED_TLS_RECORDS,
            ).forEach { invalidPreset ->
                submit(invalidPreset)
                onView(withId(R.id.validation_error))
                    .check(matches(withText(R.string.invalid_strategy_format)))
                onView(withId(R.id.active_strategy_label))
                    .check(matches(withText(R.string.active_strategy_default)))
            }
        }
    }

    @Test
    fun importOrderedTypedPresetAndKeepListenerStopped() {
        ActivityScenario.launch(MainActivity::class.java).use {
            submit(DpiPresetFixtures.ORDERED)

            onView(withId(R.id.validation_error))
                .check(matches(withText(R.string.validation_error_empty)))
            onView(withId(R.id.active_strategy_label)).check { view, noViewFoundException ->
                assertTrue("Active preset label was not found", noViewFoundException == null)
                val label = (view as TextView).text.toString()
                val firstSplit = label.indexOf("split(3)")
                val secondSplit = label.indexOf("split(8)")
                assertTrue("Active preset name and engine version must be visible", label.contains("Custom ordered") && label.contains("ByeDPI 0.17.3"))
                assertTrue("Native-validated operation summary must preserve declared order", firstSplit >= 0 && secondSplit > firstSplit)
            }
            assertTrue("Import/validation must not start the Proxy listener", isListenerClosed())
        }
    }

    private fun submit(json: String) {
        onView(withId(R.id.strategy_json_input))
            .perform(replaceText(json), closeSoftKeyboard())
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
