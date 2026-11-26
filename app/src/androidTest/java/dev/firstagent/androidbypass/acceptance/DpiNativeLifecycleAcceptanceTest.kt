package dev.firstagent.androidbypass.acceptance

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.ByedpiValidatorClient
import io.github.firstagentdev.byezapret.ByedpiValidatorService
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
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
        val invalid = validate(context, listOf("--port", "not-a-port"))
        assertTrue("Malformed numeric input must be a native rejection, got $invalid", invalid.code == ByedpiValidatorService.RESULT_REJECTED)
        assertTrue("Native rejection must have an actionable diagnostic", invalid.error.isNotBlank())
    }

    private fun validate(context: Context, arguments: List<String>): ValidationReply {
        val latch = CountDownLatch(1)
        var reply = ValidationReply(code = -1, processId = -1, processInstanceId = "", error = "timeout")
        val receiver = object : ResultReceiver(Handler(Looper.getMainLooper())) {
            override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                reply = ValidationReply(
                    code = resultCode,
                    processId = resultData?.getInt(ByedpiValidatorService.EXTRA_PROCESS_ID, -1) ?: -1,
                    processInstanceId = resultData?.getString(ByedpiValidatorService.EXTRA_PROCESS_INSTANCE_ID).orEmpty(),
                    error = resultData?.getString(ByedpiValidatorService.EXTRA_ERROR).orEmpty(),
                )
                latch.countDown()
            }
        }
        val intent = Intent(context, ByedpiValidatorService::class.java)
            .setAction(ByedpiValidatorService.ACTION_VALIDATE)
            .putExtra(ByedpiValidatorService.EXTRA_ARGUMENTS, arguments.toTypedArray())
            .putExtra(ByedpiValidatorService.EXTRA_CALLBACK, receiver)
        context.startService(intent)
        if (!latch.await(8, TimeUnit.SECONDS)) {
            context.stopService(intent)
            fail("Timed out waiting for disposable native validator")
        }
        return reply
    }

    private data class ValidationReply(
        val code: Int,
        val processId: Int,
        val processInstanceId: String,
        val error: String,
    )
}
