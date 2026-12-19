package io.github.firstagentdev.byezapret

/**
 * Local-JVM harness stub (compile seam only): the real [ByedpiEngineClient] drags in the
 * Android service chain. Behavior mirrors the real pure members 1:1 — keep in sync with
 * app/src/main/kotlin/io/github/firstagentdev/byezapret/ByedpiEngineClient.kt (the local
 * acceptance suite pins the literals against the product sources).
 */
object ByedpiEngineClient {
    const val REVISION: String = "e2684772fbda45f2ff4fc220922a010370534216"

    fun neutralDefaultArguments(): List<String> = listOf(
        "--ip", "127.0.0.1",
        "--port", "1080",
    )
}
