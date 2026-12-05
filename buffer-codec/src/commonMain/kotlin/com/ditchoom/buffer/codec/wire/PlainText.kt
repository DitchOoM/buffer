package com.ditchoom.buffer.codec.wire

/** [WireText.isPlain]. */
internal expect fun plainText(
    text: String,
    forbids: Long,
): Boolean

/**
 * [WireText.isPlain] char by char, with no branch per char: OR every char together (non-ASCII
 * shows above 0x7F) and OR in [forbids]' bit for chars below 64; one test at the end.
 */
internal fun plainTextByIndex(
    text: String,
    forbids: Long,
): Boolean {
    var high = 0
    var hit = 0L
    for (i in 0 until text.length) {
        val c = text[i].code
        high = high or c
        hit = hit or plainHit(c, forbids)
    }
    return high < 0x80 && hit and 1L == 0L
}

/** 1 in bit 0 when [c] is below 64 and [forbids] has its bit. */
@Suppress("NOTHING_TO_INLINE")
internal inline fun plainHit(
    c: Int,
    forbids: Long,
): Long = (forbids ushr c) and ((c - 64).toLong() ushr 63)
