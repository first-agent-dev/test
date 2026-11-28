package io.github.firstagentdev.byezapret

/** Narrow JNI boundary for the pinned HEV adapter and its app-owned TUN lifecycle. */
object HevNativeBridge {
    const val PINNED_REVISION = "867e1e59dcf30ed75c0ee840991e441539fafb92"
    const val INITIALIZED = 0
    const val INITIALIZATION_FAILED = -1
    const val STOPPED_BEFORE_READY = -2

    fun interface InitializationCallback {
        /** Called after HEV has parsed configuration and initialized the supplied TUN fd. */
        fun onInitialized(result: Int)
    }

    init {
        System.loadLibrary("hev_socks5_tunnel")
    }

    external fun nativeRevision(): String
    external fun nativeStats(): LongArray

    /** Blocks on the calling worker thread until nativeStop() stops the initialized tunnel. */
    external fun nativeRun(config: String, tunFd: Int, callback: InitializationCallback): Int

    /** Requests cooperative shutdown. The Java owner closes its TUN descriptor after nativeRun returns. */
    external fun nativeStop(): Boolean
}
