package dev.firstagent.androidbypass.acceptance

import io.github.firstagentdev.byezapret.ClientHello
import io.github.firstagentdev.byezapret.ConnectionEnd
import io.github.firstagentdev.byezapret.EngineDefaults
import io.github.firstagentdev.byezapret.EngineLine
import io.github.firstagentdev.byezapret.EnginePort
import io.github.firstagentdev.byezapret.Outcome
import io.github.firstagentdev.byezapret.Relay
import io.github.firstagentdev.byezapret.TcpSocketState
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

        bench.udp().use { udp ->
            for (last in listOf(7, 8, 7)) {
                val packet = udp.send(RelayBench.ip("192.0.2.$last"), 53, "ping$last")
                assertArrayEquals("destination $last answers for itself", packet, udp.receive())
            }
        }
        assertEquals("every destination has its own engine association", setOf("192.0.2.7", "192.0.2.8"), bench.neutral.udpDestinations.toSet())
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

    /**
     * CT-I07-6.1 (INV10.11, B3/P4): the engine's own refusal (non-zero SOCKS5 code) is recorded as
     * ENGINE_REFUSED with the code — told apart from a TCP connect that never happened (NO_TCP).
     */
    @Test
    fun engineRefusalIsRecordedWithItsSocksCode() {
        RelayBench().use { bench ->
            bench.engine.refuse += "192.0.2.1"
            val (socket, code) = bench.connect("rr1.googlevideo.com")
            assertEquals("the app still gets the engine's code", 5, code)
            socket.close()
            val record = bench.record()
            val attempt = record.attempts.single()
            assertEquals(Outcome.ENGINE_REFUSED, attempt.outcome)
            assertEquals(5, attempt.engineCode)
            assertEquals(5, record.json().getJSONArray("attempts").getJSONObject(0).getInt("engine_code"))
        }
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
            assertEquals(listOf(Outcome.ENGINE_REFUSED, Outcome.OK), bench.record().attempts.map { it.outcome })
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

    /** CT-I07-13.1 (INV9.12, B14): the dial limit 1-3 caps the picked addresses; 2 is the old choice. */
    @Test
    fun pickAddressesHonoursTheDialLimit() {
        val v6 = listOf(address("2001:db8::1"), address("2001:db8::2"))
        val v4 = listOf(address("192.0.2.1"), address("192.0.2.2"))
        assertEquals(listOf(v6[0]), Relay.pickAddresses(v6 + v4, 1))
        assertEquals(listOf(v6[0], v4[0]), Relay.pickAddresses(v6 + v4, 2))
        assertEquals(listOf(v6[0], v4[0], v6[1]), Relay.pickAddresses(v6 + v4, 3))
    }

    /** CT-I07-2.4. The relay chooses the sites and the ports; the engine gets the strategy alone. */
    @Test
    fun theEngineGetsTheStrategyWithoutSitesAndPort() {
        val sites = ":googlevideo.com\nexample.com"
        val line = EngineDefaults.lineOf(
            listOf("--hosts", sites, "--split", "3+s", "--auto", "torst", "--hosts", sites, "--fake-sni", "1080.example.com", "--ip", "127.0.0.1", "--port", "1080"),
        )
        assertEquals(listOf("--split", "3+s", "--auto", "torst", "--fake-sni", "1080.example.com", "--ip", "127.0.0.1"), line.arguments)
        assertEquals(setOf("googlevideo.com", "example.com"), line.hosts)
        assertEquals("nothing selected", emptySet<String>(), EngineDefaults.lineOf(listOf("--port", "1080", "--split", "1")).hosts)

        val many = EngineDefaults.lineOf(listOf("--split", "1", "--hosts", ":" + "a.example.com\n".repeat(1_000)))
        assertTrue("a long list of sites is no obstacle", many.fits)
        assertFalse("a long strategy is", EngineLine(listOf("x".repeat(4_097)), emptySet()).fits)
        assertFalse(EngineLine(List(129) { "x" }, emptySet()).fits)
    }

    /** CT-I07-2.4: the strategy touches only the sites the user has selected. */
    @Test
    fun onlySelectedServicesGoThroughTheStrategy() = RelayBench(sockets = { NOT_RECEIVED }).use { bench ->
        fun ask(address: ByteArray, sni: String): Boolean {
            val hello = RelayBench.hello(sni)
            val (socket, code) = bench.connect(address)
            assertEquals(0, code)
            socket.getOutputStream().write(hello)
            assertEquals("$sni answers", 22, socket.getInputStream().read())
            socket.close()
            val strategy = bench.engine.firstReads.poll()
            val neutral = bench.neutral.firstReads.poll()
            assertArrayEquals("one engine gets the whole hello", hello, checkNotNull(strategy ?: neutral).second)
            assertTrue("the other one gets nothing", strategy == null || neutral == null)
            return strategy != null
        }

        assertTrue("a selected site", ask(RelayBench.name("rr1.googlevideo.com"), "rr1.googlevideo.com"))
        assertEquals("pool-11", bench.record().attempts.single().strategy)
        assertFalse("another site", ask(RelayBench.name("example.com"), "example.com"))
        assertTrue("only the address is known, the hello names a selected site", ask(RelayBench.ip("192.0.2.9"), "rr2.googlevideo.com"))
        val record = bench.record()
        assertEquals("changing the copy is not a second attempt", listOf(Outcome.OK to "pool-11"), record.attempts.map { it.outcome to it.strategy })
        assertEquals("rr2.googlevideo.com", record.host)
        assertFalse("only the address is known, the hello names another site", ask(RelayBench.ip("192.0.2.9"), "example.com"))
        assertFalse("some clients write an address as a name", ask(RelayBench.name("192.0.2.9"), "example.com"))

        bench.udp().use { udp ->
            for (host in listOf("voice.example.com", "rr3.googlevideo.com")) {
                udp.send(RelayBench.name(host), 5_000, host)
                udp.receive()
            }
        }
        assertEquals("UDP follows the same rule", 1 to 1, bench.engine.udpDestinations.size to bench.neutral.udpDestinations.size)

        bench.switchTo(bench.route(services = emptyMap()))
        assertTrue("nothing is selected: every site", ask(RelayBench.name("example.com"), "example.com"))
        assertTrue("and every address", ask(RelayBench.ip("192.0.2.9"), "example.com"))
        assertEquals(emptyList<Throwable>(), bench.failures.toList())
    }

    /** CT-I07-2.3: without QUIC the app turns to TCP, where the strategies work. Nothing else over UDP may suffer. */
    @Test
    fun closesQuicOnlyForSelectedServices() = RelayBench().use { bench ->
        bench.udp().use { udp ->
            fun answered(address: ByteArray, port: Int, text: String) {
                udp.send(address, port, text)
                val answer = String(udp.receive(), Charsets.ISO_8859_1) // a site asked by name answers from its address
                assertEquals("the only answer so far", text, answer.takeLast(text.length))
            }
            repeat(3) { udp.send(RelayBench.name("rr1.googlevideo.com"), 443, "quic") }
            udp.send(RelayBench.name("rr2.googlevideo.com"), 443, "quic")
            answered(RelayBench.name("example.com"), 443, "QUIC of another site")
            answered(RelayBench.ip("192.0.2.9"), 443, "QUIC to an address without a name")
            answered(RelayBench.name("rr1.googlevideo.com"), 5_000, "another port of a selected site")
            assertEquals("once per address, not per datagram", 2, bench.quicClosed.get())

            bench.switchTo(bench.route(services = emptyMap()))
            answered(RelayBench.name("rr3.googlevideo.com"), 443, "nothing is selected")
            bench.switchTo(bench.route())
            answered(RelayBench.name("rr3.googlevideo.com"), 443, "a working exchange outlives the change")
            assertEquals(2, bench.quicClosed.get())
        }
        assertEquals("closed QUIC has no record of its own", listOf("rr1.googlevideo.com", "rr3.googlevideo.com"),
            listOf(bench.record(), bench.record()).map { it.host }.sorted())
        assertEquals(emptyList<Throwable>(), bench.failures.toList())
    }

    /** CT-I07-2.2: a switch must not break what works, nor leave the app waiting for what does not. */
    @Test
    fun switchKeepsAnsweredConnectionsAndFreesUnansweredOnes() = RelayBench(
        dns = { host -> listOf(address(if ("silent" in host) "192.0.2.2" else "192.0.2.1")) },
        sockets = { NOT_RECEIVED },
    ).use { bench ->
        bench.engine.silent += "192.0.2.2"
        bench.neutral.silent += "192.0.2.2"
        fun open(host: String) = bench.connect(host).first.also { it.getOutputStream().write(RelayBench.hello(host)) }

        val answered = open("rr1.googlevideo.com").also { assertEquals(22, it.getInputStream().read()) }
        val waiting = open("silent.googlevideo.com")
        val foreign = open("silent.example.com")
        val greeted = bench.greet().also { assertEquals(5, it.getInputStream().read()) }
        val udp = bench.udp()
        udp.send(RelayBench.name("rr1.googlevideo.com"), 5_000, "one")
        udp.receive()
        Thread.sleep(2_100) // from here on an unanswered hello is a verdict, not impatience

        bench.switchTo(bench.route(bench.nextEngine, "pool-12"))
        assertEquals("the app may try again at once", -1, waiting.getInputStream().read())
        val lost = bench.record()
        assertEquals(listOf(Outcome.HELLO_LOST to "pool-11"), lost.attempts.map { it.outcome to it.strategy })
        assertEquals(ConnectionEnd.STOPPED, lost.end)

        val fresh = open("rr2.googlevideo.com").also { assertEquals(22, it.getInputStream().read()) }
        assertEquals("a new connection goes to the new copy", 1, bench.nextEngine.firstReads.size)
        fresh.close()
        assertEquals("pool-12", bench.record().attempts.single().strategy)

        greeted.getInputStream().read()
        greeted.getOutputStream().write(byteArrayOf(5, 1, 0) + RelayBench.name("rr3.googlevideo.com") + byteArrayOf(1, 187.toByte()))
        assertEquals("a connection without a request survives", 5, greeted.getInputStream().read())
        greeted.close()
        assertEquals("and asks the new copy", "pool-12", bench.record().attempts.single().strategy)

        answered.soTimeout = 300
        ByteArray(104).also(DataInputStream(answered.getInputStream())::readFully)
        assertThrowsTimeout { answered.getInputStream().read() }
        foreign.soTimeout = 300
        assertThrowsTimeout { foreign.getInputStream().read() }
        udp.send(RelayBench.name("rr1.googlevideo.com"), 5_000, "two")
        udp.receive()
        assertEquals("an answered UDP exchange stays too", 0, bench.nextEngine.udpDestinations.size)

        bench.closeLinks(EnginePort(1, bench.engine.port, "pool-11"))
        assertEquals("the old copy goes away with its connections", -1, answered.getInputStream().read())
        val records = listOf(bench.record(), bench.record())
        assertEquals("they keep the strategy they went through", setOf("tcp pool-11", "udp pool-11"), records.map { "${it.proto} ${it.attempts.single().strategy}" }.toSet())
        udp.send(RelayBench.name("rr1.googlevideo.com"), 5_000, "three")
        udp.receive()
        assertEquals("the next datagram opens it through the new copy", 1, bench.nextEngine.udpDestinations.size)
        foreign.close()
        udp.close()
        assertEquals(emptyList<Throwable>(), bench.failures.toList())
    }

    /** The same rule when the user stops the proxy: the journal must not call a lost hello "cancelled". */
    @Test
    fun aStopReportsWhatTheRequestHasComeTo() {
        val bench = RelayBench(sockets = { NOT_RECEIVED })
        bench.engine.silent += "192.0.2.1"
        val hello = RelayBench.hello("rr1.googlevideo.com")
        val old = bench.connect("rr1.googlevideo.com").first.also { it.getOutputStream().write(hello) }
        Thread.sleep(2_100)
        val young = bench.connect("rr2.googlevideo.com").first.also { it.getOutputStream().write(hello) }
        Thread.sleep(100)
        bench.close()
        assertEquals(
            mapOf("rr1.googlevideo.com" to Outcome.HELLO_LOST, "rr2.googlevideo.com" to Outcome.CANCELLED),
            listOf(bench.record(), bench.record()).associate { it.host to it.attempts.single().outcome },
        )
        old.close()
        young.close()
    }

    private fun assertThrowsTimeout(read: () -> Int) {
        val got = try { read() } catch (_: SocketTimeoutException) { null }
        assertEquals("the connection must stay open and quiet", null, got)
    }

    private companion object {
        /** Connected, and the ClientHello has not been acknowledged. */
        val NOT_RECEIVED = listOf(TcpSocketState(state = 1, acked = 1, received = 0, unacked = 1, retransmits = 3))
    }
}
