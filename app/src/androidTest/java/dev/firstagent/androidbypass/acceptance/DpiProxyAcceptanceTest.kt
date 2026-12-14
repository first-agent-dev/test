package dev.firstagent.androidbypass.acceptance

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.Espresso.pressBack
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.closeSoftKeyboard
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.action.ViewActions.scrollTo
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withContentDescription
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import io.github.firstagentdev.byezapret.MainActivity
import io.github.firstagentdev.byezapret.R
import java.io.BufferedReader
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DpiProxyAcceptanceTest {
    @get:Rule
    val serviceCleanup = AcceptanceServiceCleanupRule { description ->
        if (description.methodName in setOf(
                "startProxyAndCompleteRealSocksRequest",
                "startProxyWithImportedPresetAndCompleteRealSocksRequest",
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
    fun startProxyAndCompleteRealSocksRequest() {
        HttpFixture().use { fixture ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue(
                    "Engine readiness callback must update the UI after the SOCKS5 greeting",
                    awaitStatusContains(scenario, R.id.proxy_status, DpiPresetFixtures.REVISION, 5_000),
                )

                val response = try {
                    Socks5Client.get("127.0.0.1", 1080, fixture.port)
                } catch (_: IOException) {
                    null
                }
                assertNotNull(
                    "Tapping Start Proxy must create a SOCKS5 path that completes a real HTTP request",
                    response,
                )
                fixture.assertObservedExpectedHealthRequest()
                assertEquals("SOCKS5 must return the complete deterministic fixture response", HttpFixture.EXPECTED_RESPONSE, response)

                onView(withId(R.id.stop_proxy_button)).perform(click())
                assertTrue("Stop Proxy must release the listener", awaitPortClosed("127.0.0.1", 1080))
            }
        }
    }

    @Test
    fun startProxyWithImportedPresetAndCompleteRealSocksRequest() {
        HttpFixture().use { fixture ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                onView(withContentDescription("Открыть настройки ByeDPI")).perform(click())
                InstrumentationRegistry.getInstrumentation().targetContext
                    .getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("cli", DpiPresetFixtures.ORDERED_CLI))
                onView(withId(R.id.strategy_editor_open_button)).perform(scrollTo(), click())
                onView(withId(R.id.strategy_editor_add_clipboard_button)).perform(scrollTo(), click())
                pressBack()
                scenario.onActivity { activity ->
                    val container = activity.findViewById<LinearLayout>(R.id.settings_strategy_list)
                    (container.getChildAt(0) as TextView).performClick()
                }
                onView(withId(R.id.strategy_preview_label))
                    .check(matches(withText(containsString(DpiPresetFixtures.REVISION))))
                assertTrue(
                    "Imported preset must become active only after native dry validation",
                    awaitStatusContains(scenario, R.id.strategy_preview_label, DpiPresetFixtures.REVISION, 8_000),
                )
                pressBack()

                onView(withId(R.id.start_proxy_button)).perform(click())
                assertTrue(
                    "The selected imported ByeDPI engine must report readiness",
                    awaitStatusContains(scenario, R.id.proxy_status, DpiPresetFixtures.REVISION, 5_000),
                )

                val response = try {
                    Socks5Client.get("127.0.0.1", 1080, fixture.port)
                } catch (_: IOException) {
                    null
                }
                assertNotNull(
                    "The imported custom preset must start the pinned ByeDPI engine and complete a real SOCKS request",
                    response,
                )
                fixture.assertObservedExpectedHealthRequest()
                assertEquals("SOCKS5 must return the complete deterministic fixture response", HttpFixture.EXPECTED_RESPONSE, response)

                onView(withId(R.id.stop_proxy_button)).perform(click())
                assertTrue("Stop must release the engine listener", awaitPortClosed("127.0.0.1", 1080))
            }
        }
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
                current = activity.findViewById<android.widget.TextView>(viewId).text.toString()
            }
            if (expected in current) return true
            Thread.sleep(50)
        }
        return false
    }

    private fun awaitPortClosed(host: String, port: Int): Boolean =
        AcceptanceServiceCleanup.awaitPortClosed(host, port, timeoutMs = 3_000L)
}

private class HttpFixture : Closeable {
    // The SOCKS5 request below deliberately targets IPv4 127.0.0.1; bind the fixture to the
    // same address family instead of relying on the emulator's possibly IPv6-first loopback.
    private val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
    @Volatile private var observedRequestLines: List<String>? = null
    @Volatile private var requestHeadersTerminated = false
    @Volatile private var workerFailure: Throwable? = null
    private val worker = Thread {
        try {
            server.accept().use { client ->
                client.soTimeout = 2_000
                val reader = BufferedReader(InputStreamReader(client.getInputStream(), StandardCharsets.US_ASCII))
                val requestLines = mutableListOf<String>()
                val requestLine = reader.readLine()
                if (requestLine != null) requestLines += requestLine
                while (true) {
                    val header = reader.readLine() ?: break
                    if (header.isEmpty()) {
                        requestHeadersTerminated = true
                        break
                    }
                    requestLines += header
                }
                observedRequestLines = requestLines
                val expectedRequest =
                    requestLine == HEALTH_REQUEST &&
                        "Host: fixture" in requestLines &&
                        "Connection: close" in requestLines &&
                        requestHeadersTerminated
                val response = if (expectedRequest) {
                    EXPECTED_RESPONSE
                } else {
                    "HTTP/1.1 400 Bad Request\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                }
                client.getOutputStream().apply {
                    write(response.toByteArray(StandardCharsets.US_ASCII))
                    flush()
                }
            }
        } catch (failure: Throwable) {
            workerFailure = failure
        }
    }.apply {
        name = "byezapret-http-fixture"
        isDaemon = true
        start()
    }

    val port: Int = server.localPort

    fun assertObservedExpectedHealthRequest() {
        worker.join(3_000)
        assertFalse("HTTP fixture worker must finish after the response is read", worker.isAlive)
        workerFailure?.let { throw AssertionError("HTTP fixture failed while reading the request", it) }
        val requestLines = observedRequestLines
            ?: throw AssertionError("The fixture must observe an HTTP request from the SOCKS client")
        assertTrue("The HTTP request must have a complete header terminator", requestHeadersTerminated)
        assertEquals("The fixture must observe the exact health request line", HEALTH_REQUEST, requestLines.firstOrNull())
        assertTrue("The fixture must observe the expected Host header", "Host: fixture" in requestLines)
        assertTrue("The fixture must observe the expected close semantics", "Connection: close" in requestLines)
    }

    override fun close() {
        runCatching { server.close() }
        worker.join(500)
    }

    companion object {
        const val HEALTH_REQUEST = "GET /health HTTP/1.1"
        const val EXPECTED_RESPONSE =
            "HTTP/1.1 200 OK\r\nContent-Length: 10\r\nConnection: close\r\n\r\nfixture-ok"
    }
}

private object Socks5Client {
    fun get(host: String, proxyPort: Int, fixturePort: Int): String {
        val socket = connectEventually(host, proxyPort)
        socket.use { client ->
            client.soTimeout = 3_000
            val input = client.getInputStream()
            val output = client.getOutputStream()

            output.write(byteArrayOf(0x05, 0x01, 0x00))
            output.flush()
            assertEquals(listOf(0x05, 0x00), readFully(input, 2).map { it.toInt() and 0xff })

            val address = InetAddress.getByName("127.0.0.1").address
            output.write(byteArrayOf(0x05, 0x01, 0x00, 0x01) + address + byteArrayOf(
                ((fixturePort ushr 8) and 0xff).toByte(),
                (fixturePort and 0xff).toByte(),
            ))
            output.flush()
            val reply = readFully(input, 10)
            assertEquals("SOCKS5 CONNECT must be accepted", 0, reply[1].toInt() and 0xff)

            output.write(
                "GET /health HTTP/1.1\r\nHost: fixture\r\nConnection: close\r\n\r\n"
                    .toByteArray(StandardCharsets.US_ASCII),
            )
            output.flush()
            return input.readBytes().toString(StandardCharsets.US_ASCII)
        }
    }

    private fun connectEventually(host: String, port: Int): Socket {
        val deadline = System.nanoTime() + 4_000_000_000L
        var lastFailure: IOException? = null
        while (System.nanoTime() < deadline) {
            val socket = Socket()
            try {
                socket.connect(InetSocketAddress(host, port), 200)
                return socket
            } catch (failure: IOException) {
                lastFailure = failure
                runCatching { socket.close() }
                Thread.sleep(75)
            }
        }
        throw IOException("SOCKS5 listener did not become available on $host:$port", lastFailure)
    }

    private fun readFully(input: InputStream, length: Int): ByteArray {
        val bytes = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val count = input.read(bytes, offset, length - offset)
            if (count < 0) throw SocketTimeoutException("SOCKS5 response ended before $length bytes")
            offset += count
        }
        return bytes
    }
}
