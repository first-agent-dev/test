package android.content

import java.io.File

/** Local-run stub: moderate Context/Intent surface for non-UI closure files. */
open class Context {
    val noBackupFilesDir: File get() = File("/tmp/f4stubs/nobackup").apply { mkdirs() }
    val filesDir: File get() = File("/tmp/f4stubs/files").apply { mkdirs() }
    val cacheDir: File get() = File("/tmp/f4stubs/cache").apply { mkdirs() }
    val packageName: String get() = "io.github.firstagentdev.byezapret"

    /** Mirror of the platform API: app-specific media dirs, elements nullable, no permission needed. */
    fun getExternalMediaDirs(): Array<File?>? = arrayOf(File("/tmp/f4stubs/media/io.github.firstagentdev.byezapret").apply { mkdirs() })

    val applicationContext: Context get() = this
    val packageManager: Any get() = this

    fun getSystemService(name: String): Any? = null
    fun startService(intent: Intent): Any? = null
    fun startForegroundService(intent: Intent): Any? = null
    fun stopService(intent: Intent): Boolean = false
    fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
        throw UnsupportedOperationException("local stub: getSharedPreferences")

    companion object {
        const val MODE_PRIVATE = 0
    }
}

class Intent {
    constructor()
    constructor(packageContext: Context, cls: Class<*>)

    var flags: Int = 0

    fun setPackage(packageName: String?): Intent = this
    fun setAction(action: String?): Intent = this
    fun setClassName(packageName: String?, className: String?): Intent = this
    fun putExtra(name: String, value: Long?): Intent = this
    fun putExtra(name: String, value: Int?): Intent = this
    fun putExtra(name: String, value: String?): Intent = this
    fun putExtra(name: String, value: Boolean?): Intent = this
    fun getLongExtra(name: String, default: Long): Long = default
    fun getIntExtra(name: String, default: Int): Int = default
    fun getStringExtra(name: String): String? = null
    fun getBooleanExtra(name: String, default: Boolean): Boolean = default
    fun hasExtra(name: String): Boolean = false
}

object IntentFlags {
    const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
}
