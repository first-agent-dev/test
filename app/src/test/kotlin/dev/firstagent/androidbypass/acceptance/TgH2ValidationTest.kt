package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.TgH2MediaTransport
import io.github.firstagentdev.byezapret.TgStats
import io.github.firstagentdev.byezapret.TgTransportResources
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * TEST-I04-4.2 / CT-I04-4.2: Loopback HTTP validation suite for TgH2MediaTransport.
 */
class TgH2ValidationTest {

    private fun runLoopbackServer(
        handler: (method: String, path: String, out: OutputStream) -> Unit,
    ): Pair<ServerSocket, java.util.concurrent.ExecutorService> {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val exec = Executors.newCachedThreadPool()
        exec.submit {
            while (!server.isClosed) {
                val sock = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                exec.submit {
                    sock.use { s ->
                        try {
                            val reader = BufferedReader(InputStreamReader(s.getInputStream()))
                            val reqLine = reader.readLine() ?: return@submit
                            val parts = reqLine.split(" ")
                            val method = parts.getOrElse(0) { "GET" }
                            val path = parts.getOrElse(1) { "/" }
                            var contentLength = 0
                            while (true) {
                                val line = reader.readLine() ?: break
                                if (line.isEmpty()) break
                                if (line.lowercase().startsWith("content-length:")) {
                                    contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                                }
                            }
                            if (contentLength > 0) {
                                val discard = CharArray(contentLength)
                                var remaining = contentLength
                                while (remaining > 0) {
                                    val n = reader.read(discard, 0, remaining)
                                    if (n <= 0) break
                                    remaining -= n
                                }
                            }
                            handler(method, path, s.getOutputStream())
                        } catch (_: IOException) {
                        }
                    }
                }
            }
        }
        return server to exec
    }

    @Test
    fun hungPostCompletesWithinCallTimeout() {
        val (server, exec) = runLoopbackServer { _, _, _ ->
            Thread.sleep(5_000L)
        }
        val resources = TgTransportResources()
        val shortClient = resources.h2HttpClient.newBuilder()
            .callTimeout(400, TimeUnit.MILLISECONDS)
            .readTimeout(400, TimeUnit.MILLISECONDS)
            .build()
        val routeFailures = AtomicInteger(0)
        try {
            val transport = TgH2MediaTransport(
                client = shortClient,
                onRouteFailure = { _, _ -> routeFailures.incrementAndGet() },
            )
            val conn = transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/api")
            conn.send(ByteArray(16) { 1 })
            try {
                conn.receive()
                fail("Expected IOException on hung POST")
            } catch (_: IOException) {
                // Expected timeout failure.
            }
            assertEquals(1, routeFailures.get())
            conn.close()
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun redirect301OnPostIsNotFollowed() {
        val targetHits = AtomicInteger(0)
        val (server, exec) = runLoopbackServer { _, path, out ->
            if (path == "/redirected") {
                targetHits.incrementAndGet()
                out.write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\n\r\n1234".toByteArray())
            } else {
                out.write("HTTP/1.1 301 Moved Permanently\r\nLocation: /redirected\r\nContent-Length: 0\r\n\r\n".toByteArray())
            }
            out.flush()
        }
        val resources = TgTransportResources()
        val stats = TgStats()
        try {
            val transport = TgH2MediaTransport(client = resources.h2HttpClient, stats = stats)
            val conn = transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/api")
            conn.send(ByteArray(16) { 2 })
            try {
                conn.receive()
                fail("Expected 301 redirect to fail POST")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("301"))
            }
            assertEquals(0, targetHits.get())
            assertEquals(1L, stats.snapshot()["h2_redirect_rejected"])
            conn.close()
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun html200BodyIsRejectedAndCounted() {
        val (server, exec) = runLoopbackServer { _, _, out ->
            val html = "<html>blocked</html>".toByteArray()
            out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${html.size}\r\n\r\n".toByteArray())
            out.write(html)
            out.flush()
        }
        val resources = TgTransportResources()
        val stats = TgStats()
        try {
            val transport = TgH2MediaTransport(client = resources.h2HttpClient, stats = stats)
            val conn = transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/api")
            conn.send(ByteArray(16) { 3 })
            try {
                conn.receive()
                fail("Expected text/html 200 reply to be rejected")
            } catch (e: IOException) {
                assertTrue(e.message!!.contains("HTML"))
            }
            assertEquals(1L, stats.snapshot()["h2_html_rejected"])
            conn.close()
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun oversizeMisalignedAndNegative4ByteMtprotoRepliesAreRejected() {
        val mode = AtomicInteger(0)
        val (server, exec) = runLoopbackServer { _, _, out ->
            when (mode.get()) {
                0 -> {
                    val oversize = TgH2MediaTransport.MAX_PACKET_BYTES + 1
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $oversize\r\n\r\n".toByteArray())
                }
                1 -> {
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 5\r\n\r\n12345".toByteArray())
                }
                else -> {
                    val err = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-404).array()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 4\r\n\r\n".toByteArray())
                    out.write(err)
                }
            }
            out.flush()
        }
        val resources = TgTransportResources()
        val stats = TgStats()
        try {
            val transport = TgH2MediaTransport(client = resources.h2HttpClient, stats = stats)
            val url = "http://127.0.0.1:${server.localPort}/api"

            // 1. Oversize > 4 MiB
            mode.set(0)
            transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected oversize rejection")
                } catch (_: IOException) {
                }
            }
            assertEquals(1L, stats.snapshot()["h2_oversize_rejected"])

            // 2. Misaligned (5 bytes)
            mode.set(1)
            transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected misaligned rejection")
                } catch (_: IOException) {
                }
            }
            assertEquals(1L, stats.snapshot()["h2_misaligned_rejected"])

            // 3. 4-byte negative MTProto transport error
            mode.set(2)
            transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected negative 4-byte MTProto error")
                } catch (e: IOException) {
                    assertTrue(e.message!!.contains("-404"))
                }
            }
            assertEquals(1L, stats.snapshot()["h2_mtproto_transport_error"])
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun http429SurfacesNativeErrorWithoutCoolingWhile520CoolsRoute() {
        val statusToSend = AtomicInteger(429)
        val (server, exec) = runLoopbackServer { _, _, out ->
            val code = statusToSend.get()
            out.write("HTTP/1.1 $code Error\r\nContent-Length: 0\r\n\r\n".toByteArray())
            out.flush()
        }
        val resources = TgTransportResources()
        val routeFailures = AtomicInteger(0)
        try {
            val transport = TgH2MediaTransport(
                client = resources.h2HttpClient,
                onRouteFailure = { _, _ -> routeFailures.incrementAndGet() },
            )
            val url = "http://127.0.0.1:${server.localPort}/api"

            statusToSend.set(429)
            transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                val reply = conn.receive()!!
                assertEquals(-429, ByteBuffer.wrap(reply).order(ByteOrder.LITTLE_ENDIAN).int)
            }
            assertEquals("429 must not trigger route cooldown", 0, routeFailures.get())

            statusToSend.set(520)
            transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected 520 to fail channel")
                } catch (_: IOException) {
                }
            }
            assertEquals("520 must trigger route cooldown", 1, routeFailures.get())
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun preflight405IsAcceptedWhilePost405FailsAndHttp11PlainReplyIsAcceptedAndCounted() {
        val (server, exec) = runLoopbackServer { method, path, out ->
            if (path == "/405") {
                out.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\n\r\n".toByteArray())
            } else {
                val payload = ByteArray(16) { 0x7A }
                out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: ${payload.size}\r\n\r\n".toByteArray())
                if (method != "HEAD") out.write(payload)
            }
            out.flush()
        }
        val resources = TgTransportResources()
        val stats = TgStats()
        try {
            val transport = TgH2MediaTransport(client = resources.h2HttpClient, stats = stats)

            // Preflight 405 accepted
            val preflight405 = transport.preflightReply("http://127.0.0.1:${server.localPort}/405")
            assertTrue(TgH2MediaTransport.isPreflightAccepted(preflight405))

            // POST 405 fails
            transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/405").use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected POST 405 to fail")
                } catch (e: IOException) {
                    assertTrue(e.message!!.contains("405"))
                }
            }

            // Plain HTTP/1.1 200 reply accepted and counted as h2_downgraded_replies
            transport.openChannel(2, -2, "example.test", "2:example.test", "http://127.0.0.1:${server.localPort}/api").use { conn ->
                conn.send(ByteArray(16))
                val reply = conn.receive()!!
                assertArrayEquals(ByteArray(16) { 0x7A }, reply)
            }
            assertEquals(1L, stats.snapshot()["h2_downgraded_replies"])
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun protocolViolationsCoolRouteWhileNativeMtprotoErrorDoesNot() {
        // Upstream boundary (proxy/cf_h2.py:794-801): a native MTProto transport error is
        // re-raised without cooling the domain, while ValueError/BufferError/OSError cool it.
        // Removing onRouteFailure from the oversize, misaligned or streamed-oversize paths must
        // fail this test.
        val mode = AtomicInteger(0)
        val (server, exec) = runLoopbackServer { _, _, out ->
            when (mode.get()) {
                0 -> {
                    val oversize = TgH2MediaTransport.MAX_PACKET_BYTES + 1
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: $oversize\r\n\r\n".toByteArray())
                }
                1 -> out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 5\r\n\r\n12345".toByteArray())
                2 -> {
                    val err = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(-404).array()
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nContent-Length: 4\r\n\r\n".toByteArray())
                    out.write(err)
                }
                else -> {
                    // Chunked stream that blows the 4 MiB bound while it is being read. There is
                    // no Content-Length, so the declared-length check cannot fire and the failure
                    // must come from readBoundedBody - i.e. through the mid-transfer catch that
                    // has to cool the route (upstream cf_h2.py:751-752 BufferError -> :799-801).
                    out.write("HTTP/1.1 200 OK\r\nContent-Type: application/octet-stream\r\nTransfer-Encoding: chunked\r\n\r\n".toByteArray())
                    val chunk = ByteArray(64 * 1024) { 0x41 }
                    val chunkHeader = "${chunk.size.toString(16)}\r\n".toByteArray()
                    val target = TgH2MediaTransport.MAX_PACKET_BYTES + chunk.size
                    var written = 0
                    while (written < target) {
                        out.write(chunkHeader)
                        out.write(chunk)
                        out.write("\r\n".toByteArray())
                        written += chunk.size
                    }
                    out.write("0\r\n\r\n".toByteArray())
                }
            }
            out.flush()
        }
        val resources = TgTransportResources()
        val routeFailures = AtomicInteger(0)
        try {
            val transport = TgH2MediaTransport(
                client = resources.h2HttpClient,
                onRouteFailure = { _, _ -> routeFailures.incrementAndGet() },
            )
            val url = "http://127.0.0.1:${server.localPort}/api"

            fun expectFailure(label: String) {
                transport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                    conn.send(ByteArray(16))
                    try {
                        conn.receive()
                        fail("Expected $label to fail the channel")
                    } catch (_: IOException) {
                    }
                }
            }

            mode.set(0)
            expectFailure("oversize declaration")
            assertEquals("Oversize body must cool the route", 1, routeFailures.get())

            mode.set(1)
            expectFailure("misaligned body")
            assertEquals("Misaligned body must cool the route", 2, routeFailures.get())

            mode.set(2)
            expectFailure("native 4-byte MTProto error")
            assertEquals("A native MTProto error must not cool the route", 2, routeFailures.get())

            mode.set(3)
            expectFailure("streamed oversize body")
            assertEquals("A mid-transfer read failure must cool the route", 3, routeFailures.get())
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }

    @Test
    fun productionH2ClientHasNoCallTimeoutAndHas65sReadWriteTimeouts() {
        val resources = TgTransportResources()
        try {
            val h2 = resources.h2HttpClient
            assertEquals("h2HttpClient must not set a whole-call timeout (CT-I04-5.1 / Q47)", 0, h2.callTimeoutMillis)
            assertEquals("h2HttpClient readTimeout must match upstream 65s", 65_000, h2.readTimeoutMillis)
            assertEquals("h2HttpClient writeTimeout must match upstream 65s", 65_000, h2.writeTimeoutMillis)
            assertEquals("h2HttpClient connectTimeout must be 4s for fast cf_tls->cf_plain fallback", 4_000, h2.connectTimeoutMillis)
            assertEquals(
                "DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS must match upstream 65s",
                65_000L,
                TgH2MediaTransport.DEFAULT_SLOT_ACQUIRE_TIMEOUT_MS,
            )
        } finally {
            resources.close()
        }
    }

    @Test
    fun slowChunkedStreamOutlives400msReadTimeoutWithoutCallTimeoutButFailsWithCallTimeout() {
        val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        val exec = Executors.newCachedThreadPool()
        val resources = TgTransportResources()
        try {
            exec.submit {
                while (!server.isClosed) {
                    val sock = try {
                        server.accept()
                    } catch (_: IOException) {
                        break
                    }
                    exec.submit {
                        sock.use { client ->
                            val input = client.getInputStream()
                            val buf = ByteArray(4096)
                            val acc = StringBuilder()
                            while (true) {
                                val r = input.read(buf)
                                if (r <= 0) break
                                acc.append(String(buf, 0, r, Charsets.ISO_8859_1))
                                if (acc.contains("\r\n\r\n")) break
                            }
                            val out = client.getOutputStream()
                            val header = "HTTP/1.1 200 OK\r\n" +
                                "Content-Type: application/octet-stream\r\n" +
                                "Transfer-Encoding: chunked\r\n" +
                                "Connection: close\r\n\r\n"
                            out.write(header.toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                            // Stream 6 chunks of 8 bytes spaced by 150ms (~900ms total > 400ms),
                            // so each individual read completes within 400ms while total call > 400ms.
                            val chunk = "8\r\n12345678\r\n".toByteArray(Charsets.ISO_8859_1)
                            repeat(6) {
                                Thread.sleep(150)
                                out.write(chunk)
                                out.flush()
                            }
                            out.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                            out.flush()
                        }
                    }
                }
            }

            val url = "http://127.0.0.1:${server.localPort}/api"

            // Case 1: readTimeout=400ms, NO callTimeout => succeeds (~900ms total).
            val noCallTimeoutClient = resources.httpClient.newBuilder()
                .readTimeout(400, TimeUnit.MILLISECONDS)
                .writeTimeout(400, TimeUnit.MILLISECONDS)
                .callTimeout(0, TimeUnit.MILLISECONDS)
                .build()
            val okTransport = TgH2MediaTransport(client = noCallTimeoutClient)
            okTransport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                val reply = conn.receive()
                assertNotNull("Slow continuous stream must succeed without callTimeout", reply)
                assertEquals(48, reply!!.size)
            }

            // Case 2: same server with callTimeout=400ms => fails (mutation kill for R1).
            val cappedClient = resources.httpClient.newBuilder()
                .readTimeout(400, TimeUnit.MILLISECONDS)
                .writeTimeout(400, TimeUnit.MILLISECONDS)
                .callTimeout(400, TimeUnit.MILLISECONDS)
                .build()
            val cappedTransport = TgH2MediaTransport(client = cappedClient)
            cappedTransport.openChannel(2, -2, "example.test", "2:example.test", url).use { conn ->
                conn.send(ByteArray(16))
                try {
                    conn.receive()
                    fail("Expected whole-call callTimeout(400ms) to abort ~900ms continuous stream")
                } catch (_: IOException) {
                    // Expected
                }
            }
        } finally {
            resources.close()
            server.close()
            exec.shutdownNow()
        }
    }
}
