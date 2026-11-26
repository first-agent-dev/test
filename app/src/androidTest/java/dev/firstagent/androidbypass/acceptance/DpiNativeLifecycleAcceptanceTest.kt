package dev.firstagent.androidbypass.acceptance

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.ByedpiValidatorClient
import java.net.InetAddress
import java.net.ServerSocket
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiNativeLifecycleAcceptanceTest {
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

            val second = ByedpiValidatorClient.validateImportedLine(context, "-s2", reservedPort.localPort)
            assertTrue("A second typed validation must succeed in a fresh process", second is ByedpiValidatorClient.ValidationResult.Accepted)
            val acceptedSecond = second as ByedpiValidatorClient.ValidationResult.Accepted
            assertNotEquals(
                "Each validation must discard parser/getopt globals with its process",
                acceptedFirst.processInstanceId,
                acceptedSecond.processInstanceId,
            )
            assertTrue("Repeated dry validation must not bind the reserved listener port", reservedPort.isBound && !reservedPort.isClosed)

            val unsupported = ByedpiValidatorClient.validateImportedLine(context, "--definitely-unsupported", reservedPort.localPort)
            assertTrue("Importer must reject unsupported source syntax before native validation", unsupported is ByedpiValidatorClient.ValidationResult.Rejected)
            assertTrue("Rejected input must not launch native validation", (unsupported as ByedpiValidatorClient.ValidationResult.Rejected).processId == -1)
            assertTrue("Rejected validation must leave the port owner untouched", reservedPort.isBound && !reservedPort.isClosed)
        }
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
}
