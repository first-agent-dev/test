package io.github.firstagentdev.byezapret

/** JNI entry points used only inside the isolated native service processes. */
object ByedpiNativeBridge {
    init {
        System.loadLibrary("byedpi")
    }

    external fun nativeValidate(arguments: Array<String>): Int
    external fun nativeRun(arguments: Array<String>): Int
    external fun nativeRequestStop()
    external fun nativeListenerBound(): Boolean

    /** Engine copies, one library file each: see engine_copies.c and [NativeEngineCopy]. */
    external fun nativeCopyLoad(slot: Int): Boolean
    external fun nativeCopyRun(slot: Int, arguments: Array<String>): Int
    external fun nativeCopyBound(slot: Int): Boolean
    external fun nativeCopyRequestStop(slot: Int)
    external fun nativeCopyUnload(slot: Int): Boolean

    /** `TCP_INFO` of this process' sockets to the address; see [TcpSocketState.parse]. Null: cannot be read. */
    external fun nativeTcpSockets(address: ByteArray, port: Int): LongArray?
}
