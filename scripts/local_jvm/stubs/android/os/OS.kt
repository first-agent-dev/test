package android.os

/** Local-run stub: Build/Bundle/ResultReceiver/Handler/Looper surface for closure files. */
object Build {
    object VERSION {
        const val SDK_INT = 35
    }

    object VERSION_CODES {
        const val Q = 29
        const val S = 31
        const val TIRAMISU = 33
    }
}

class Bundle {
    fun putLong(key: String, value: Long) {}
    fun putInt(key: String, value: Int) {}
    fun putString(key: String, value: String?) {}
    fun putBoolean(key: String, value: Boolean) {}
    fun getLong(key: String, default: Long): Long = default
    fun getInt(key: String, default: Int): Int = default
    fun getString(key: String): String? = null
    fun getBoolean(key: String, default: Boolean): Boolean = default
    fun containsKey(key: String): Boolean = false
}

open class ResultReceiver(handler: Handler?) {
    constructor(handler: Handler?, flags: Int) : this(handler)

    open fun send(resultCode: Int, resultData: Bundle?) {}
}

class Handler(looper: Looper?) {
    fun post(runnable: Runnable): Boolean = false
    fun postDelayed(runnable: Runnable, delayMs: Long): Boolean = false
    fun removeCallbacks(runnable: Runnable) {}
}

object Process {
    @JvmStatic
    fun myPid(): Int = 0

    @JvmStatic
    fun killProcess(pid: Int) {}
}

class Looper private constructor() {
    companion object {
        @JvmStatic
        fun getMainLooper(): Looper = Looper()

        @JvmStatic
        fun myLooper(): Looper? = null
    }
}
