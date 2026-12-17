package okio

/** Compile-only stub of the okio ByteString surface used by tg transports. */
class ByteString private constructor() {
    fun utf8(): String = ""
    fun toByteArray(): ByteArray = ByteArray(0)

    companion object {
        @JvmStatic
        fun String.toByteString(): ByteString = ByteString()

        @JvmStatic
        fun ByteArray.toByteString(): ByteString = ByteString()
    }
}
