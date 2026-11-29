package dev.firstagent.androidbypass.acceptance

import android.os.SystemClock
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice

/** Scrolls partially clipped controls fully into the viewport before Espresso taps them. */
internal object AcceptanceUi {
    fun clickContentDescription(description: String) {
        revealByContentDescription(description)
        onView(withContentDescription(description)).perform(click())
    }

    fun revealByContentDescription(description: String, maxSwipes: Int = 6) {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val selector = By.desc(description)
        repeat(maxSwipes + 1) { attempt ->
            val target = device.findObject(selector)
                ?: throw AssertionError("Could not find accessibility control '$description'")
            val bounds = target.bounds
            val visible = target.visibleBounds
            if (bounds.width() > 0 && bounds.height() > 0 &&
                visible.width() >= bounds.width() * 0.9f &&
                visible.height() >= bounds.height() * 0.9f
            ) return
            if (attempt == maxSwipes) {
                throw AssertionError(
                    "Control '$description' remained clipped after $maxSwipes swipes: " +
                        "bounds=$bounds visible=$visible display=${device.displayWidth}x${device.displayHeight}",
                )
            }
            val startX = device.displayWidth / 2
            val startY = (device.displayHeight * 0.82f).toInt()
            val endY = (device.displayHeight * 0.32f).toInt()
            device.swipe(startX, startY, startX, endY, 8)
            SystemClock.sleep(100)
        }
    }
}
