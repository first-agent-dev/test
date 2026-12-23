package dev.firstagent.androidbypass.acceptance

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.firstagentdev.byezapret.ByedpiCliImporter
import io.github.firstagentdev.byezapret.EnginePort
import io.github.firstagentdev.byezapret.EnginePorts
import io.github.firstagentdev.byezapret.ImportResult
import io.github.firstagentdev.byezapret.NativeEngineCopy
import io.github.firstagentdev.byezapret.StrategyPool
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** CT-I07-2.1 (INV9): what only Android can show — real library copies load, run side by side and unload. */
@RunWith(AndroidJUnit4::class)
class EnginePortsAcceptanceTest {
    /** TEST-I07-2.1-A. */
    @Test
    fun sixCopiesRunTogetherAndFiftySwapsLeakNothing() {
        val exits = ArrayList<EnginePort>()
        val ports = EnginePorts(
            copies = List(EnginePorts.COPIES, ::NativeEngineCopy),
            closeLinks = {},
            onExit = { synchronized(exits) { exits += it } },
        )
        val lines = StrategyPool.entries.map { it.id to engineLine(it.sourceLine) }
        ports.use {
            val neutral = checkNotNull(ports.openNeutral()) { "the copy without bypass did not start" }
            val five = lines.take(5).map { (id, line) -> checkNotNull(ports.open(id, line)) { "$id did not start" } }
            for (port in five + neutral) assertTrue("$port must answer the SOCKS greeting", greets(port))

            val before = descriptors()
            var slowest = 0L
            repeat(SWAPS) { swap ->
                val (id, line) = lines[(swap + 5) % lines.size]
                val startedAt = System.nanoTime()
                val port = checkNotNull(ports.open(id, line)) { "swap $swap: $id did not start" }
                assertTrue("swap $swap: $port must answer the SOCKS greeting", greets(port))
                slowest = maxOf(slowest, (System.nanoTime() - startedAt) / 1_000_000)
            }
            assertTrue("the copy without bypass outlives all swaps", greets(neutral))
            val after = descriptors()
            Log.i("EnginePorts", "swaps=$SWAPS slowest=${slowest}ms descriptors before=$before after=$after")
            assertEquals("spare descriptors of the engine must not pile up", before.spare, after.spare)
            assertTrue("open files: $before, then $after", after.all <= before.all + 10)
            assertEquals("no copy may end by itself", emptyList<EnginePort>(), synchronized(exits) { exits.toList() })
            assertTrue("a swap must not be noticeable: $slowest ms", slowest < 1_000)
        }
        assertEquals("closing is not a failure", emptyList<EnginePort>(), synchronized(exits) { exits.toList() })
    }

    private fun engineLine(source: String): List<String> =
        (ByedpiCliImporter.parse(source) as ImportResult.Accepted).preset.toNativeArgv() + EnginePorts.NEUTRAL_LINE

    private fun greets(port: EnginePort): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port.port), 1_000)
            socket.soTimeout = 1_000
            socket.getOutputStream().write(byteArrayOf(5, 1, 0))
            socket.getInputStream().run { read() == 5 && read() == 0 }
        }
    } catch (_: IOException) {
        false
    }

    /** [spare]: links to the file behind descriptor 0, which the engine duplicates twice at every start. */
    private data class Descriptors(val all: Int, val spare: Int)

    private fun descriptors(): Descriptors {
        val targets = File("/proc/self/fd").listFiles().orEmpty()
            .mapNotNull { runCatching { Files.readSymbolicLink(it.toPath()).toString() }.getOrNull() }
        return Descriptors(targets.size, targets.count { it == "/dev/null" })
    }

    private companion object {
        const val SWAPS = 50
    }
}
