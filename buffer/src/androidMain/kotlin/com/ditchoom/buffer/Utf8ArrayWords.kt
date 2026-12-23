package com.ditchoom.buffer

// Android.
internal actual object Utf8ArrayWords {
    actual val AVAILABLE: Boolean = false

    actual fun word(
        array: ByteArray,
        index: Int,
    ): Long = throw UnsupportedOperationException("no byte-array view on Android")
}
