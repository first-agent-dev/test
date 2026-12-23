package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ClientHello
import io.github.firstagentdev.byezapret.EngineDefaults
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Relay
import io.github.firstagentdev.byezapret.TcpSocketState
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** CT-I07-1.1 (INV9): all traffic passes the relay unchanged, one engine connection per app connection. */
class RelayTest {
    private fun address(text: String): InetAddress = InetAddress.getByName(text)

    @Test
    fun forwardsTcpAndUdpAndSendsTheClientHelloInOnePiece() = RelayBench().use { bench ->
        val body = RelayBench.record(22, 100) + (1..200).flatMap { RelayBench.record(23, 10_000).toList() }.toByteArray()
        bench.engine.answers["192.0.2.1"] = body
        val hello = RelayBench.hello("rr1.googlevideo.com", padding = 1_500)
        val (socket, code) = bench.connect("rr1.googlevideo.com")
        assertEquals(0, code)
        for (piece in listOf(hello.copyOf(3), hello.copyOfRange(3, 700), hello.copyOfRange(700, hello.size))) {
            socket.getOutputStream().write(piece)
            Thread.sleep(40)
        }
        val received = ByteArray(body.size).also(DataInputStream(socket.getInputStream())::readFully)
        assertArrayEquals("the answer passes unchanged", body, received)
        assertArrayEquals("the engine sees the ClientHello in one read", hello, checkNotNull(bench.engine.firstReads.poll(5, TimeUnit.SECONDS)).second)
        socket.close()

        bench.greet().use { control ->
            val input = DataInputStream(control.getInputStream())
            input.readUnsignedShort()
            control.getOutputStream().write(byteArrayOf(5, 3, 0, 1, 0, 0, 0, 0, 0, 0))
            val answer = ByteArray(10).also(input::readFully)
            val port = (answer[8].toInt() and 0xff shl 8) or (answer[9].toInt() and 0xff)
            DatagramSocket().use { udp ->
                udp.soTimeout = 5_000
                for (last in listOf(7, 8, 7)) {
                    val packet = byteArrayOf(0, 0, 0, 1, 192.toByte(), 0, 2, last.toByte(), 0, 53) + "ping$last".toByteArray()
                    udp.send(DatagramPacket(packet, packet.size, LOCAL, port))
                    val reply = DatagramPacket(ByteArray(100), 100).also(udp::receive)
                    assertArrayEquals("destination $last answers for itself", packet, reply.data.copyOf(reply.length))
                }
            }
        }
        assertEquals("every destination has its own engine association", setOf("192.0.2.7", "192.0.2.8"), bench.engine.udpDestinations.toSet())
        assertEquals(emptyList<Throwable>(), bench.failures.toList())
    }

    @Test
    fun slowNameOfOneSiteDoesNotDelayOthers() = RelayBench(
        dns = { host -> if (host.startsWith("slow")) Thread.sleep(5_000); listOf(address("192.0.2.1")) },
    ).use { bench ->
        val stuck = Thread { runCatching { bench.connect("slow.example.com") } }.apply { isDaemon = true; start() }
        Thread.sleep(100)
        val started = System.nanoTime()
        bench.connect("fast.example.com").first.close()
        assertTrue("another site must not wait", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 2_000)
        stuck.interrupt()
    }

    @Test
    fun triesTheSecondAddressOnlyWhenTheFirstNeverConnected() {
        val both = { _: String -> listOf(address("192.0.2.1"), address("192.0.2.2")) }
        val hello = RelayBench.hello("rr1.googlevideo.com")

        RelayBench(dns = both).use { bench ->
            bench.engine.refuse += "192.0.2.1"
            val (socket, code) = bench.connect("rr1.googlevideo.com")
            assertEquals("the app does not notice the dead address", 0, code)
            socket.getOutputStream().write(hello)
            assertEquals(22, socket.getInputStream().read())
            socket.close()
            assertEquals(listOf(Outcome.NO_TCP, Outcome.OK), bench.record().attempts.map { it.outcome })
        }

        // With a domain list the engine answers "connected" before it connects: only the kernel knows.
        fun cutWith(state: Int): Pair<List<Outcome>, Int> = RelayBench(
            dns = both,
            sockets = { listOf(TcpSocketState(state, 0, 0, 1, 0)) },
        ).use { bench ->
            bench.engine.cut += "192.0.2.1"
            bench.engine.cutDelayMs = 100
            val (socket, _) = bench.connect("rr1.googlevideo.com")
            socket.getOutputStream().write(hello)
            val first = socket.getInputStream().read()
            socket.close()
            bench.record().attempts.map { it.outcome } to first
        }
        assertEquals("nothing was sent, so the hello may be repeated", listOf(Outcome.NO_TCP, Outcome.OK) to 22, cutWith(state = 2))
        assertEquals("the server may have seen the hello: no repeat", listOf(Outcome.RESET) to -1, cutWith(state = 1))
    }

    @Test
    fun hungEngineIsVisibleOnThePublicPort() = RelayBench().use { bench ->
        bench.engine.hung = true
        bench.greet().use { socket ->
            socket.soTimeout = 500
            val answer = try {
                socket.getInputStream().read()
            } catch (_: SocketTimeoutException) {
                null
            }
            assertEquals("no answer while the engine is silent", null, answer)
        }
        bench.engine.close()
        val dead = bench.greet().use { socket -> try { socket.getInputStream().read() } catch (_: IOException) { -1 } }
        assertEquals("a dead engine closes the connection", -1, dead)
    }

    @Test
    fun readsTheServerNameAndPicksAnotherAddressFamily() {
        assertEquals("rr1.googlevideo.com", ClientHello.serverName(RelayBench.hello("rr1.googlevideo.com")))
        assertEquals("a cut hello has no name", null, ClientHello.serverName(RelayBench.hello("rr1.googlevideo.com").copyOf(60)))
        val v6 = listOf(address("2001:db8::1"), address("2001:db8::2"))
        assertEquals(listOf(v6[0], address("192.0.2.1")), Relay.pickAddresses(v6 + address("192.0.2.1")))
        assertEquals(v6, Relay.pickAddresses(v6))
    }

    @Test
    fun onlyTheEnginePortChangesBehindTheRelay() {
        val arguments = listOf("--ip", "127.0.0.1", "--port", "1080", "-s3+s", "-H", ":1080.example.com")
        assertEquals(
            listOf("--ip", "127.0.0.1", "--port", "40123", "-s3+s", "-H", ":1080.example.com"),
            EngineDefaults.behindRelay(arguments, 40123),
        )
    }
}
