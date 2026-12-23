import java.io.*
import java.net.*
import java.util.concurrent.*
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock

/*
 * Bench prototype, not production code: HEV -> this relay -> unpatched ByeDPI copies, one recipe per port.
 * Args: listen port, first engine port (recipe N listens on first + N, 0 = no bypass), number of recipes.
 */
class Group(val name: String, val suffixes: List<String>, val recipes: List<Int>, val blockQuic: Boolean = true) {
    @Volatile var winner = recipes[0]
    val leader = ReentrantLock()
}
class Flow(val host: String, val group: String) { var recipe = 0; var tries = StringBuilder(); var ttfb = 0L; var down = 0L; var up = 0L; @Volatile var connectFail = false; var pause = 0L; var stall = "-"; val t0 = System.nanoTime()
    fun ms() = (System.nanoTime() - t0) / 1_000_000 }

/** Counts how much of the current TLS record is still to come. Reads the open 5-byte headers only. */
class Records {
    private val head = ByteArray(5); private var have = 0; private var left = 0
    val inside get() = have > 0 || left > 0
    fun feed(b: ByteArray, n: Int) { var i = 0; while (i < n) {
        if (left > 0) { val k = minOf(left, n - i); left -= k; i += k; continue }
        head[have++] = b[i++]
        if (have == 5) { left = (head[3].toInt() and 255 shl 8) or (head[4].toInt() and 255); have = 0 }
    } }
}
class Relay(val port: Int, val enginePort: Int, val groups: List<Group>, val firstByteMs: Int) {
    val cpu = Executors.newCachedThreadPool { Thread(null, it, "r", 256 * 1024).apply { isDaemon = true } }
    val dns = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()
    val lookups = AtomicInteger(); val quicDropped = AtomicInteger()
    fun groupOf(h: String) = groups.firstOrNull { g -> g.suffixes.any { h == it || h.endsWith(".$it") } }
    fun resolve(h: String): List<InetAddress> {
        dns[h]?.let { if (it.first > System.nanoTime()) return it.second }
        lookups.incrementAndGet()
        val a = InetAddress.getAllByName(h).sortedBy { it is Inet6Address }
        dns[h] = Pair(System.nanoTime() + 60_000_000_000, a); return a
    }
    fun run() { val l = ServerSocket(port, 256, InetAddress.getByName("127.0.0.1")); while (true) { val c = l.accept(); cpu.execute { c.use { try { handle(it) } catch (_: IOException) {} } } } }

    fun handle(c: Socket) {
        c.tcpNoDelay = true
        val i = DataInputStream(BufferedInputStream(c.getInputStream(), 32768)); val o = c.getOutputStream()
        i.readByte(); i.skipBytes(i.readUnsignedByte()); o.write(byteArrayOf(5, 0))
        i.readByte(); val cmd = i.readUnsignedByte(); i.readByte()
        val (host, p) = addr(i)
        if (cmd == 3) return udp(c, o)
        o.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
        val first = firstRequest(c, i)
        val name = if (host[0].isDigit() && host.last().isDigit() || ':' in host) sni(first) ?: host else host
        val g = groupOf(name); val f = Flow(name, g?.name ?: "-")
        val up = open(host, p, first, g, f)
        if (up == null) { log(f, "EXHAUSTED"); return }
        up.first.use { u ->
            val head = up.second; f.down += head.size; if (head.isNotEmpty()) o.write(head)
            val t = cpu.submit { try { val b = ByteArray(32768); while (true) { val n = i.read(b); if (n < 0) break; f.up += n; u.getOutputStream().write(b, 0, n) }; u.shutdownOutput() } catch (_: IOException) { u.close() } }
            var end = "CLOSED"; var last = System.nanoTime(); var asked = f.up
            val rec = Records().apply { feed(head, head.size) }
            // A long pause is a stall only if the server owes us something: the rest of a record or an answer.
            fun gap() { val now = System.nanoTime(); val ms = (now - last) / 1_000_000; last = now
                if (ms >= 5000 && f.stall != "record" && f.stall != "answer") f.stall = if (rec.inside) "record" else if (f.up > asked) "answer" else "idle"
                f.pause = maxOf(f.pause, ms); asked = f.up }
            try { val b = ByteArray(65536); val ui = u.getInputStream(); while (true) { val n = ui.read(b); if (n < 0) break; gap(); rec.feed(b, n); f.down += n; o.write(b, 0, n) } } catch (e: IOException) { end = "BROKEN" }
            gap()
            c.close(); t.cancel(true); log(f, end)
        }
    }
    /** Whole TLS record or whatever arrived; the engine must see the complete ClientHello in one buffer. */
    fun firstRequest(c: Socket, i: DataInputStream): ByteArray {
        val b = ByteArray(16645); var n = 0; c.soTimeout = 300
        try { while (n < b.size) {
            val r = i.read(b, n, b.size - n); if (r < 0) break; n += r
            if (b[0].toInt() != 22) break
            if (n >= 5 && n >= 5 + ((b[3].toInt() and 255 shl 8) or (b[4].toInt() and 255))) break
        } } catch (_: SocketTimeoutException) {}
        c.soTimeout = 0; return b.copyOf(n)
    }
    /** Success = first server byte. Moves the group winner only if another recipe succeeded for the same request. */
    fun open(host: String, p: Int, first: ByteArray, g: Group?, f: Flow): Pair<Socket, ByteArray>? {
        if (g == null || first.isEmpty()) return attempt(host, p, first, 0, f, 30_000)
        val w = g.winner
        attempt(host, p, first, w, f, firstByteMs)?.let { return it }
        if (f.connectFail) return null            // no TCP: no recipe can help, do not walk the ladder
        val lead = g.leader.tryLock()
        if (!lead) { g.leader.lock(); g.leader.unlock(); if (g.winner != w) attempt(host, p, first, g.winner, f, firstByteMs)?.let { return it }; return null }
        try {
            for (r in g.recipes) if (r != w) attempt(host, p, first, r, f, firstByteMs)?.let { println("SWITCH ${g.name} $w->$r"); g.winner = r; return it }
        } finally { g.leader.unlock() }
        return null
    }
    fun attempt(host: String, p: Int, first: ByteArray, recipe: Int, f: Flow, tmo: Int): Pair<Socket, ByteArray>? {
        val addrs = try { resolve(host) } catch (_: IOException) { f.tries.append(" dns-fail"); return null }
        for (a in addrs.take(2)) {
            val s = Socket(); var stage = "engine"
            try {
                s.tcpNoDelay = true; s.connect(InetSocketAddress("127.0.0.1", enginePort + recipe), 500)
                val o = s.getOutputStream(); val i = DataInputStream(s.getInputStream()); s.soTimeout = 3000; stage = "connect"
                o.write(byteArrayOf(5, 1, 0)); i.readShort()
                val b = a.address; o.write(byteArrayOf(5, 1, 0, if (b.size == 4) 1 else 4) + b + byteArrayOf((p shr 8).toByte(), p.toByte()))
                val h = ByteArray(4); i.readFully(h); i.skipBytes(if (h[3].toInt() == 4) 18 else 6)
                if (h[1].toInt() != 0) { f.tries.append(" $recipe:connect-${h[1]}"); f.connectFail = true; s.close(); continue }
                if (first.isEmpty()) { s.soTimeout = 0; return Pair(s, first) }
                o.write(first); s.soTimeout = tmo; stage = "no-reply"
                val r = ByteArray(16384); val n = i.read(r)
                if (n > 0 && !(first[0].toInt() == 22 && r[0].toInt() != 22)) { s.soTimeout = 0; f.recipe = recipe; f.connectFail = false; f.ttfb = f.ms(); f.tries.append(" $recipe:ok"); return Pair(s, r.copyOf(n)) }
                f.tries.append(" $recipe:" + if (n > 6 && r[0].toInt() == 21) "alert-${r[6]}" else if (n > 0) "not-tls" else "cut"); s.close(); return null
            } catch (e: IOException) { f.tries.append(" $recipe:$stage"); s.close(); if (stage == "no-reply") return null; f.connectFail = stage == "connect" }
        }
        return null
    }
    fun udp(c: Socket, o: OutputStream) {
        val inn = DatagramSocket(0, InetAddress.getByName("127.0.0.1")); val out = DatagramSocket(); val lp = inn.localPort
        o.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, (lp shr 8).toByte(), lp.toByte()))
        var client: SocketAddress? = null; val heads = ConcurrentHashMap<SocketAddress, ByteArray>()
        cpu.execute { try { val b = ByteArray(65535); while (true) { val d = DatagramPacket(b, b.size); inn.receive(d); client = d.socketAddress
            val i = DataInputStream(ByteArrayInputStream(b, 3, d.length - 3)); val (h, p) = addr(i); val off = d.length - i.available(); val g = groupOf(h)
            if (g != null && g.blockQuic && p == 443) { quicDropped.incrementAndGet(); continue }
            val to = InetSocketAddress(resolve(h)[0], p); heads[to] = b.copyOf(off); out.send(DatagramPacket(b, off, d.length - off, to)) } } catch (_: IOException) {} }
        cpu.execute { try { val b = ByteArray(65535); while (true) { val d = DatagramPacket(b, b.size); out.receive(d); val h = heads[d.socketAddress] ?: continue
            val m = h + b.copyOf(d.length); inn.send(DatagramPacket(m, m.size, client)) } } catch (_: IOException) {} }
        try { while (c.getInputStream().read() >= 0); } catch (_: IOException) {} finally { inn.close(); out.close() }
    }
    fun addr(i: DataInputStream): Pair<String, Int> { val h = when (i.readUnsignedByte()) { 1 -> InetAddress.getByAddress(ByteArray(4).also(i::readFully)).hostAddress; 4 -> InetAddress.getByAddress(ByteArray(16).also(i::readFully)).hostAddress
        else -> String(ByteArray(i.readUnsignedByte()).also(i::readFully)).lowercase() }; return Pair(h, i.readUnsignedShort()) }
    fun sni(h: ByteArray): String? = try { val b = java.nio.ByteBuffer.wrap(h); b.position(43); b.position(b.position() + 1 + b.get(b.position())); b.position(b.position() + 2 + b.getShort(b.position())); b.position(b.position() + 1 + b.get(b.position())); b.getShort()
        var r: String? = null; while (r == null && b.remaining() > 4) { val t = b.getShort().toInt(); val l = b.getShort().toInt(); if (t == 0) r = String(h, b.position() + 5, l - 5) else b.position(b.position() + l) }; r } catch (_: Exception) { null }
    fun log(f: Flow, end: String) = println("FLOW ${f.host} g=${f.group} r=${f.recipe} ttfb=${f.ttfb} up=${f.up} down=${f.down} pause=${f.pause} stall=${f.stall} ms=${f.ms()} end=$end tries=[${f.tries.trim()}]")
}
fun main(a: Array<String>) {
    val recipes = (1..a[2].toInt()).toList()
    val gs = listOf(Group("video", listOf("googlevideo.com"), recipes), Group("yt-ui", listOf("youtube.com"), recipes))
    println("READY"); Relay(a[0].toInt(), a[1].toInt(), gs, 2000).run()
}
