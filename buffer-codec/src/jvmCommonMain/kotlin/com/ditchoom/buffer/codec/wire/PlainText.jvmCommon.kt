package com.ditchoom.buffer.codec.wire

// String.charAt has one branch profile for the whole process. Once anything has read a UTF-16
// string through it (the first String.format does), C2 inlines its UTF-16 side into every caller as
// an out-of-line call, and a loop over charAt stops unrolling: ASCII text takes about twice as long.
// getChars copies Latin-1 text with an intrinsic and leaves a loop with no call in it.
internal actual fun plainText(
    text: String,
    forbids: Long,
): Boolean {
    val n = text.length
    if (n == 0) return true // an aliased topic: skip the thread-local lookup
    val window = plainWindow.get()
    var high = 0
    var hit = 0L
    var from = 0
    while (from < n) {
        val count = minOf(WINDOW_CHARS, n - from)
        text.toCharArray(window, 0, from, from + count)
        for (i in 0 until count) {
            val c = window[i].code
            high = high or c
            hit = hit or plainHit(c, forbids)
        }
        from += count
    }
    return high < 0x80 && hit and 1L == 0L
}

private const val WINDOW_CHARS = 256

private val plainWindow: ThreadLocal<CharArray> = ThreadLocal.withInitial { CharArray(WINDOW_CHARS) }
