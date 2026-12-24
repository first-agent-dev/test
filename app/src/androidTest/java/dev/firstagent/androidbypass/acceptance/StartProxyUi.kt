package dev.firstagent.androidbypass.acceptance

import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.NoMatchingRootException
import androidx.test.espresso.NoMatchingViewException
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.firstagentdev.byezapret.R

/** Taps Start Proxy and closes the empty-selection notice (CT-I07-1.6) if no service is selected. */
internal fun startProxyFromUi() {
    onView(withId(R.id.start_proxy_button)).perform(scrollTo(), click())
    try {
        onView(withText(R.string.empty_selection_ok)).inRoot(isDialog()).perform(click())
    } catch (_: NoMatchingRootException) {
        // A service is selected, so there is no notice.
    } catch (_: NoMatchingViewException) {
        // Another dialog is on top; the calling test checks its own screen.
    }
}
