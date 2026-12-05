package com.ditchoom.buffer

/**
 * Text is read a window of chars at a time, never one `CharSequence.get` per char.
 *
 * `String.charAt` has one JVM-wide branch profile. Once any code in the process reads a UTF-16
 * string through it (locale data does: `"%7.1f".format`), C2 compiles the UTF-16 branch as an
 * out-of-line call inside every hot `charAt` loop, Latin-1 text included, and stops unrolling the
 * loop: about +6 ns on a 27-char string. `String.getChars` is a Latin-1 intrinsic with no such
 * branch in the loop, and the loops below then run over a `CharArray`.
 */
internal const val UTF8_WINDOW_CHARS = 512

// An anonymous subclass, not ThreadLocal.withInitial: this file also runs on Android below API 26.
// One window per thread, allocated on the thread's first text operation and reused after.
internal val utf8Window: ThreadLocal<CharArray> =
    object : ThreadLocal<CharArray>() {
        override fun initialValue(): CharArray = CharArray(UTF8_WINDOW_CHARS)
    }

/**
 * Copies the chars from index [from] into [window] and returns how many it copied, at least one.
 * A high surrogate that would end the window waits for the next one, so a pair is never split.
 */
internal fun CharSequence.copyToWindow(
    window: CharArray,
    from: Int,
): Int {
    var count = minOf(window.size, length - from)
    if (this is String) {
        toCharArray(window, 0, from, from + count)
    } else {
        for (k in 0 until count) window[k] = this[from + k]
    }
    if (from + count < length && Character.isHighSurrogate(window[count - 1])) count--
    return count
}

internal actual fun scanUtf8(text: CharSequence): Utf8Scan {
    val length = text.length
    if (length == 0) return Utf8Scan.of(0, -1)
    val window = utf8Window.get()
    var size = 0
    var firstUnpaired = -1
    var from = 0
    while (from < length) {
        val count = text.copyToWindow(window, from)
        val scan = scanUtf8Chars(count, from) { window[it] }
        size += scan.substitutingSize
        if (firstUnpaired < 0) scan.fold(wellFormed = {}, malformed = { firstUnpaired = it })
        from += count
    }
    return Utf8Scan.of(size, firstUnpaired)
}
