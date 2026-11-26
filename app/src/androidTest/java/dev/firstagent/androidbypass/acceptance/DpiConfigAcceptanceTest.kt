package dev.firstagent.androidbypass.acceptance

import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import org.hamcrest.Matchers.containsString
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiConfigAcceptanceTest {
    @Test
    fun rejectMalformedCliLineAndKeepLastGood() {
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.active_strategy_label))
                .check(matches(withText(R.string.active_strategy_default)))

            onView(withId(R.id.strategy_json_input))
                .perform(replaceText("-s banana"), closeSoftKeyboard())
            onView(withId(R.id.import_strategy_button)).perform(click())

            onView(withId(R.id.validation_error))
                .check(matches(withText(containsString("отклонена"))))
            onView(withId(R.id.active_strategy_label))
                .check(matches(withText(R.string.active_strategy_default)))
        }
    }
}
