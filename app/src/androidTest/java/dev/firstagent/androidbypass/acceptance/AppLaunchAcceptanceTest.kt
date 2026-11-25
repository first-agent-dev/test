package dev.firstagent.androidbypass.acceptance

import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppLaunchAcceptanceTest {
    @Test
    fun mainActivityLaunchesAndShowsProductName() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                assertEquals("ByeZapret", activity.title.toString())
                assertNotNull(activity.findViewById(R.id.start_proxy_button))
            }
        }
    }
}
