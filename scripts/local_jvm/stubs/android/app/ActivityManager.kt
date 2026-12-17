package android.app

/** Local-run stub: ActivityManager surface for non-UI closure files. */
class ActivityManager {
    val runningAppProcesses: List<RunningAppProcessInfo> = emptyList()

    class RunningAppProcessInfo {
        var processName: String? = null
        var pid: Int = 0
        var importance: Int = 0
    }

    companion object {
        const val IMPORTANCE_FOREGROUND = 100
        const val IMPORTANCE_FOREGROUND_SERVICE = 125
        const val IMPORTANCE_VISIBLE = 200
        const val IMPORTANCE_SERVICE = 300
        const val IMPORTANCE_CACHED = 400
        const val IMPORTANCE_GONE = 1000
    }
}
