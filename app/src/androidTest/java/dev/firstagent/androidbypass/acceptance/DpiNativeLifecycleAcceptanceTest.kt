package dev.firstagent.androidbypass.acceptance

import android.app.ActivityManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.ResultReceiver
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.firstagentdev.byezapret.AppContainer
import io.github.firstagentdev.byezapret.ByedpiEngineClient
import io.github.firstagentdev.byezapret.ByedpiEngineService
import io.github.firstagentdev.byezapret.ByedpiValidatorClient
import io.github.firstagentdev.byezapret.LifecycleContour
import io.github.firstagentdev.byezapret.LifecycleOutcomePhase
import io.github.firstagentdev.byezapret.LifecycleOutcomeRecord
import io.github.firstagentdev.byezapret.LifecycleOutcomeStore
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiNativeLifecycleAcceptanceTest {
    @get:Rule
    val serviceCleanup = AcceptanceServiceCleanupRule { description ->
        if (description.methodName in setOf(
                "engineReportsReadyAfterSocksGreetingAndStopReleasesPort",
                "immediateRestartAfterStopWaitsForOneShotProcessExit",
                "occupiedPortAndStartupCancellationDoNotReportRunning",
                "statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation",
                "repeatedStopAfterTerminalGetsFreshAcknowledgement",
            )
        ) {
            AcceptanceServiceCleanup.stopOwners(
                ApplicationProvider.getApplicationContext<Context>(),
                stopVpnOwner = false,
                stopProxyOwner = true,
            )
        }
    }

    @Test
    fun validateInFreshProcessWithoutBindingListener() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { reservedPort ->
            val first = ByedpiValidatorClient.validateImportedLine(context, "-s1", reservedPort.localPort)
            assertTrue("Valid typed argv must pass the pinned native parser: $first", first is ByedpiValidatorClient.ValidationResult.Accepted)
            val acceptedFirst = first as ByedpiValidatorClient.ValidationResult.Accepted
            assertTrue("Validator must report its isolated process id", acceptedFirst.processId > 0)
            assertTrue("Validator must report a process-instance identity", acceptedFirst.processInstanceId.isNotBlank())
            assertTrue("Dry validation must not bind the reserved listener port", reservedPort.isBound && !reservedPort.isClosed)
            assertTrue(
                "The one-shot validator must stop cleanly rather than be restarted by ActivityManager",
                awaitValidatorProcessExitedAndNotRestarted(context),
            )

            val second = ByedpiValidatorClient.validateImportedLine(context, "-s2", reservedPort.localPort)
            assertTrue("A second typed validation must succeed in a fresh process", second is ByedpiValidatorClient.ValidationResult.Accepted)
            val acceptedSecond = second as ByedpiValidatorClient.ValidationResult.Accepted
            assertNotEquals(
                "Each validation must discard parser/getopt globals with its process",
                acceptedFirst.processInstanceId,
                acceptedSecond.processInstanceId,
            )
            assertTrue("Repeated dry validation must not bind the reserved listener port", reservedPort.isBound && !reservedPort.isClosed)
            assertTrue(
                "Repeated one-shot validation must not leave a restarted validator process",
                awaitValidatorProcessExitedAndNotRestarted(context),
            )

            val unsupported = ByedpiValidatorClient.validateImportedLine(context, "--definitely-unsupported", reservedPort.localPort)
            assertTrue("Importer must reject unsupported source syntax before native validation", unsupported is ByedpiValidatorClient.ValidationResult.Rejected)
            assertTrue("Rejected input must not launch native validation", (unsupported as ByedpiValidatorClient.ValidationResult.Rejected).processId == -1)
            assertTrue("Rejected validation must leave the port owner untouched", reservedPort.isBound && !reservedPort.isClosed)
        }
    }

    @Test
    fun engineReportsReadyAfterSocksGreetingAndStopReleasesPort() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.start_proxy_button)).perform(click())
            assertTrue(
                "Start Proxy must complete a SOCKS5 greeting before reporting READY",
                awaitSocks5Greeting("127.0.0.1", 1080),
            )
            val enginePid = awaitEngineProcessId(context)
            assertNotNull("Ready ByeDPI engine must live in the isolated :engine process", enginePid)
            assertTrue("Engine process id must be valid", enginePid!! > 0)
            assertTrue(
                "Engine readiness callback must update the UI after the SOCKS5 greeting",
                awaitStatusContains(it, R.id.proxy_status, DpiPresetFixtures.REVISION, 5_000),
            )
            it.recreate()
            assertTrue("Activity recreation must not stop the service-owned Proxy contour", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue("The recreated Activity must reattach to the service's READY state",
                awaitStatusContains(it, R.id.proxy_status, DpiPresetFixtures.REVISION, 5_000))
            assertTrue("Activity recreation must preserve the isolated engine process", awaitEngineProcessId(context) == enginePid)
            onView(withId(R.id.stop_proxy_button)).perform(click())
        }
        assertTrue("Stop must terminate the isolated engine process", awaitEngineProcessStopped(context))
        assertTrue("Stop must release the engine listener", awaitPortClosed("127.0.0.1", 1080))
    }

    @Test
    fun immediateRestartAfterStopWaitsForOneShotProcessExit() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withId(R.id.start_proxy_button)).perform(click())
            assertTrue("Initial engine must become ready", awaitSocks5Greeting("127.0.0.1", 1080))
            val stoppedEnginePid = awaitEngineProcessId(context)
            assertNotNull("Initial engine must run in its isolated process", stoppedEnginePid)

            onView(withId(R.id.stop_proxy_button)).perform(click())
            assertTrue("Stop callback must settle the visible state", awaitStatus(scenario, context.getString(R.string.proxy_stopped)))

            // The service deliberately exits shortly after reporting STOPPED. A new START
            // during that grace period must wait for process teardown, not hit its TERMINAL state.
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.start_proxy_button).performClick()
            }
            assertTrue("Immediate restart must reach SOCKS5 readiness", awaitSocks5Greeting("127.0.0.1", 1080))
            assertTrue(
                "Immediate restart must reattach to a ready engine process",
                awaitStatusContains(scenario, R.id.proxy_status, DpiPresetFixtures.REVISION, 5_000),
            )

            onView(withId(R.id.stop_proxy_button)).perform(click())
            assertTrue("Final stop must settle", awaitStatus(scenario, context.getString(R.string.proxy_stopped)))
        }
        assertTrue("Restarted engine must eventually exit", awaitEngineProcessStopped(context))
        assertTrue("Restarted engine must release its listener", awaitPortClosed("127.0.0.1", 1080))
    }

    @Test
    fun occupiedPortAndStartupCancellationDoNotReportRunning() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ServerSocket(1080, 1, InetAddress.getByName("127.0.0.1")).use { occupiedPort ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue(
                    "A conflicting listener must end in a visible start failure, never READY",
                    awaitStatus(scenario, context.getString(R.string.proxy_start_failed)),
                )
                assertTrue("The unrelated port owner must remain bound", occupiedPort.isBound && !occupiedPort.isClosed)
                assertTrue("Bind failure must not leave an engine process", awaitEngineProcessStopped(context))
                Socket().use { probe ->
                    probe.connect(InetSocketAddress("127.0.0.1", 1080), 500)
                }
            }
        }

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            // Both clicks run in one main-thread turn. Native validation is asynchronous, so Stop
            // deterministically invalidates the pending start generation before service launch.
            scenario.onActivity { activity ->
                activity.findViewById<View>(R.id.start_proxy_button).performClick()
                activity.findViewById<View>(R.id.stop_proxy_button).performClick()
            }
            assertTrue(
                "Cancelling a pending start must remain stopped and never report READY",
                awaitStatus(scenario, context.getString(R.string.proxy_stopped)),
            )
        }
        assertTrue("Cancelled startup must leave no engine process", awaitEngineProcessStopped(context))
        assertTrue("Cancelled startup must leave no listener", awaitPortClosed("127.0.0.1", 1080))
    }

    @Test
    fun statusQueryAfterEngineTerminalRetainsActualOutcomeAcrossActivityRecreation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            onView(withId(R.id.start_proxy_button)).perform(click())
            assertTrue("Initial engine must become ready", awaitSocks5Greeting("127.0.0.1", 1080))
            onView(withId(R.id.stop_proxy_button)).perform(click())
            assertTrue("Successful terminal stop must be visible", awaitStatus(scenario, context.getString(R.string.proxy_stopped)))
            assertTrue("Stopped engine process must exit before status reattachment", awaitEngineProcessStopped(context))
            scenario.recreate()
            assertTrue(
                "Recreated Activity must query the persisted STOPPED outcome, not infer from an empty process list",
                awaitStatus(scenario, context.getString(R.string.proxy_stopped)),
            )

            ServerSocket(1080, 1, InetAddress.getByName("127.0.0.1")).use {
                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue(
                    "A failed native readiness run must settle as FAILED before owner-process exit",
                    awaitStatusContains(
                        scenario,
                        R.id.proxy_status,
                        context.getString(R.string.proxy_start_failed),
                        20_000,
                    ),
                )
                assertTrue("Failed engine process must exit before the restored Activity query", awaitEngineProcessStopped(context))
                scenario.recreate()
                assertTrue(
                    "Recreated Activity must retain FAILED rather than collapse it to STOPPED",
                    awaitStatus(scenario, context.getString(R.string.proxy_start_failed)),
                )
                scenario.onActivity { activity ->
                    val detail = activity.findViewById<TextView>(R.id.validation_error).text.toString()
                    assertTrue(
                        "Stored failure detail must survive owner-process teardown: $detail",
                        detail.contains("подтверждения готовности", ignoreCase = true),
                    )
                }
            }
        }
        assertTrue("Failure run must not leave a ByeDPI engine process", awaitEngineProcessStopped(context))
        assertTrue("Failure run must not bind the contested listener", awaitPortClosed("127.0.0.1", 1080))
    }

    @Test
    fun repeatedStopAfterTerminalGetsFreshAcknowledgement() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.start_proxy_button)).perform(click())
            assertTrue("Engine must be ready before Stop", awaitSocks5Greeting("127.0.0.1", 1080))
            onView(withId(R.id.stop_proxy_button)).perform(click())
            assertTrue("Initial Stop must settle", awaitStatus(it, context.getString(R.string.proxy_stopped)))
        }
        assertTrue("Engine process must exit before repeated terminal Stop requests", awaitEngineProcessStopped(context))

        val first = awaitExplicitStopResult(context)
        val second = awaitExplicitStopResult(context)
        assertEquals(ByedpiEngineService.RESULT_STOPPED, first.first)
        assertEquals(ByedpiEngineService.RESULT_STOPPED, second.first)
        assertEquals("Repeated Stops must acknowledge the same completed run", first.second, second.second)
        assertTrue("Repeated Stop must not recreate the native listener", awaitPortClosed("127.0.0.1", 1080))
    }

    @Test
    fun readyCallbackCannotOverwriteNewerStopState() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val orchestrator = AppContainer.orchestrator
            ?: error("app-scoped orchestrator is required for this test")
        // Bounded run ids above whatever the shared orchestrator has already observed.
        // Long.MAX_VALUE used to brick this app-scoped singleton for every later test:
        // activeRunId only moves up, so real run callbacks (runId < MAX) were dropped by
        // shouldApplyEngineCallback and every subsequent start was rejected as busy.
        val stoppedRunId = orchestrator.uiState.activeRunId + 1
        val freshRunId = stoppedRunId + 1
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                // Deliver explicit callback order on the Activity's main thread; do not depend on
                // timing between the engine's independent readiness and terminal executors.
                // Bounded ids keep any asynchronous initial STATUS result (persisted run id
                // <= activeRunId) stale without out-of-range sentinels.
                scenario.onActivity { activity ->
                    dispatchEngineResult(activity, ByedpiEngineService.RESULT_STOPPING, stoppedRunId)
                }
                onView(withId(R.id.proxy_status)).check(matches(withText(context.getString(R.string.proxy_stopping))))

                scenario.onActivity { activity ->
                    dispatchEngineResult(activity, ByedpiEngineService.RESULT_READY, stoppedRunId)
                }
                onView(withId(R.id.proxy_status)).check(matches(withText(context.getString(R.string.proxy_stopping))))

                scenario.onActivity { activity ->
                    dispatchEngineResult(activity, ByedpiEngineService.RESULT_STOPPED, stoppedRunId)
                }
                onView(withId(R.id.proxy_status)).check(matches(withText(context.getString(R.string.proxy_stopped))))

                scenario.onActivity { activity ->
                    dispatchEngineResult(activity, ByedpiEngineService.RESULT_READY, stoppedRunId)
                }
                onView(withId(R.id.proxy_status)).check(matches(withText(context.getString(R.string.proxy_stopped))))

                scenario.onActivity { activity ->
                    dispatchEngineResult(activity, ByedpiEngineService.RESULT_READY, freshRunId)
                }
                onView(withId(R.id.proxy_status)).check(
                    matches(withText(context.getString(R.string.proxy_running, ByedpiEngineClient.REVISION))),
                )
            }
        } finally {
            // Restore the sticky shared state so this test leaves no residue: opState -> IDLE
            // (rendered STOPPED) and the persisted run counter advanced past the injected ids,
            // so the next real start is adopted (runId > activeRunId), not dropped.
            AppContainer.orchestrator?.onEngineResult(ByedpiEngineService.RESULT_STOPPED, freshRunId)
            LifecycleOutcomeStore(context, LifecycleContour.BYEDPI_ENGINE).write(
                LifecycleOutcomeRecord(freshRunId, LifecycleOutcomePhase.STOPPED),
            )
        }
        // Isolation contract: a fresh scenario must already render the restored stopped state.
        ActivityScenario.launch(MainActivity::class.java).use {
            onView(withId(R.id.proxy_status)).check(
                matches(withText(context.getString(R.string.proxy_stopped))),
            )
        }
    }

    private fun dispatchEngineResult(activity: MainActivity, resultCode: Int, runId: Long) {
        // STEP-I05-2.2: engine results are owned by the app-scoped orchestrator; this
        // injection mutates the sticky state the launched Activity renders from.
        AppContainer.orchestrator?.onEngineResult(resultCode, runId)
    }

    @Test
    fun invalidNativeArgumentsNeverReportAccepted() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val invalid = ByedpiValidatorClient.validateArguments(
            context,
            listOf("--port", "not-a-port"),
            timeoutMs = 8_000,
        )
        assertTrue(
            "Malformed numeric input must be a native rejection, got $invalid",
            invalid is ByedpiValidatorClient.ValidationResult.Rejected,
        )
        val rejected = invalid as ByedpiValidatorClient.ValidationResult.Rejected
        assertTrue("Native validator must report its disposable process id", rejected.processId > 0)
        assertTrue(
            "Malformed numeric input must be rejected by the native parser, got ${rejected.reason}",
            rejected.reason.startsWith("ByeDPI отклонил конфигурацию"),
        )
    }

    /**
     * Parcel the callback once into Android's framework ResultReceiver proxy before placing it
     * in a target-app Intent. This preserves the Binder callback to this test process while
     * ensuring the target-app class loader only needs android.os.ResultReceiver, not this
     * androidTest APK's anonymous subclass.
     */
    private fun asBinderProxy(receiver: ResultReceiver): ResultReceiver {
        val parcel = Parcel.obtain()
        return try {
            receiver.writeToParcel(parcel, 0)
            parcel.setDataPosition(0)
            ResultReceiver.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private fun awaitExplicitStopResult(context: Context): Pair<Int, Long> {
        val delivered = CountDownLatch(1)
        val callbackCount = AtomicInteger(0)
        var resultCode = -1
        var runId = -1L
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(code: Int, resultData: android.os.Bundle?) {
                callbackCount.incrementAndGet()
                resultCode = code
                runId = resultData?.getLong(ByedpiEngineService.EXTRA_RUN_ID, -1L) ?: -1L
                delivered.countDown()
            }
        }
        ByedpiEngineClient.stop(context, asBinderProxy(receiver))
        assertTrue("Each terminal Stop request must receive a fresh callback", delivered.await(8, TimeUnit.SECONDS))
        Thread.sleep(250)
        assertEquals("One Stop request must not receive a duplicate terminal event", 1, callbackCount.get())
        assertTrue("Completed engine run id must be present", runId > 0L)
        return resultCode to runId
    }

    private fun awaitStatus(scenario: ActivityScenario<MainActivity>, expected: String): Boolean {
        val deadline = System.nanoTime() + 8_000_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = activity.findViewById<TextView>(R.id.proxy_status).text.toString()
            }
            if (current == expected) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitStatusContains(
        scenario: ActivityScenario<MainActivity>,
        viewId: Int,
        expected: String,
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadline) {
            var current = ""
            scenario.onActivity { activity ->
                current = activity.findViewById<TextView>(viewId).text.toString()
            }
            if (expected in current) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitSocks5Greeting(host: String, port: Int): Boolean {
        val deadline = System.nanoTime() + 4_000_000_000L
        while (System.nanoTime() < deadline) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 200)
                socket.soTimeout = 500
                socket.getOutputStream().apply {
                    write(byteArrayOf(0x05, 0x01, 0x00))
                    flush()
                }
                val input = socket.getInputStream()
                if (input.read() == 0x05 && input.read() == 0x00) return true
            } catch (_: IOException) {
                // The listener is not ready yet; retry within the fixed deadline.
            } finally {
                runCatching { socket.close() }
            }
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitValidatorProcessExitedAndNotRestarted(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val expectedName = "${context.packageName}:validator"
        val quietPeriodNanos = 1_500_000_000L
        val deadline = System.nanoTime() + 4_000_000_000L
        var absentSince = 0L
        while (System.nanoTime() < deadline) {
            val processes = manager.runningAppProcesses ?: return false
            val validatorRunning = processes.any { it.processName == expectedName }
            if (validatorRunning) {
                absentSince = 0L
            } else if (absentSince == 0L) {
                absentSince = System.nanoTime()
            } else if (System.nanoTime() - absentSince >= quietPeriodNanos) {
                return true
            }
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitEngineProcessId(context: Context): Int? {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val expectedName = "${context.packageName}:engine"
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            manager.runningAppProcesses
                ?.firstOrNull { it.processName == expectedName }
                ?.let { return it.pid }
            Thread.sleep(50)
        }
        return null
    }

    private fun awaitEngineProcessStopped(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val expectedName = "${context.packageName}:engine"
        val deadline = System.nanoTime() + 3_000_000_000L
        while (System.nanoTime() < deadline) {
            if (manager.runningAppProcesses?.none { it.processName == expectedName } == true) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitPortClosed(host: String, port: Int): Boolean =
        AcceptanceServiceCleanup.awaitPortClosed(host, port, timeoutMs = 3_000L)
}
