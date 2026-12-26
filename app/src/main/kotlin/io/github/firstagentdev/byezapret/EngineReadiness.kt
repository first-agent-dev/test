package io.github.firstagentdev.byezapret

/**
 * CT-I07-22.1 (INV11.28, A1-2): engine readiness waits for the engines to be serving behind
 * our relay — nothing else. Each native copy is bound-verified inside EnginePorts.open and
 * `isServing` flips only with the route installed, so that is the whole evidence; the old
 * SOCKS greeting to our own relay listener proved nothing beyond it and is gone. The loop
 * itself (deadline, still-starting guard, interrupted sleep) is pure here so JVM tests pin it.
 */
internal fun awaitEngineServing(
    isServing: () -> Boolean,
    stillStarting: () -> Boolean,
    sleepRetry: () -> Boolean,
    nowNanos: () -> Long = System::nanoTime,
    timeoutMs: Long,
): Boolean {
    val deadline = nowNanos() + timeoutMs * 1_000_000L
    while (nowNanos() < deadline && stillStarting()) {
        if (isServing()) return true
        if (!sleepRetry()) return false
    }
    return false
}
