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
}
