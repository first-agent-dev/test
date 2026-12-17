package android.content

/** Local-run stub: only the surface the subset touches. */
interface SharedPreferences {
    fun getString(key: String?, defValue: String?): String?
    fun contains(key: String?): Boolean
    fun edit(): Editor

    interface Editor {
        fun putString(key: String?, value: String?): Editor
        fun remove(key: String?): Editor
        fun clear(): Editor
        fun commit(): Boolean
        fun apply()
    }
}
