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

    /** `TCP_INFO` of this process' sockets to the address; see [TcpSocketState.parse]. Null: cannot be read. */
    external fun nativeTcpSockets(address: ByteArray, port: Int): LongArray?
}
