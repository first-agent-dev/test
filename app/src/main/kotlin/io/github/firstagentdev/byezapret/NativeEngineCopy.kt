package io.github.firstagentdev.byezapret

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** ByeDPI in `libbyedpi_c<slot>.so` (engine_copies.c). [EnginePorts] calls it from one thread at a time. */
internal class NativeEngineCopy(private val slot: Int) : EngineCopy {
    private var ended = CountDownLatch(0)

    override fun start(arguments: List<String>, waitMs: Long, onExit: () -> Unit): Boolean {
        if (!ByedpiNativeBridge.nativeCopyLoad(slot)) return false
        val running = CountDownLatch(1)
        ended = running
        Thread({
            ByedpiNativeBridge.nativeCopyRun(slot, arguments.toTypedArray())
            running.countDown()
            onExit()
        }, "byedpi-c$slot").apply { isDaemon = true }.start()
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (System.nanoTime() < deadline) {
            if (ByedpiNativeBridge.nativeCopyBound(slot)) return true
            if (running.await(1, TimeUnit.MILLISECONDS)) return false
        }
        return false
    }

    override fun requestStop() = ByedpiNativeBridge.nativeCopyRequestStop(slot)

    override fun stop(waitMs: Long): Boolean {
        requestStop()
        return ended.await(waitMs, TimeUnit.MILLISECONDS) && ByedpiNativeBridge.nativeCopyUnload(slot)
    }
}
