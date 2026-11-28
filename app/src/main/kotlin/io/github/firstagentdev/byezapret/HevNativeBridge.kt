package io.github.firstagentdev.byezapret

/** Narrow JNI boundary for the pinned HEV adapter; not a VPN readiness signal. */
object HevNativeBridge {
    const val PINNED_REVISION = "867e1e59dcf30ed75c0ee840991e441539fafb92"

    init {
        System.loadLibrary("hev_socks5_tunnel")
    }

    external fun nativeRevision(): String
    external fun nativeStats(): LongArray
}
