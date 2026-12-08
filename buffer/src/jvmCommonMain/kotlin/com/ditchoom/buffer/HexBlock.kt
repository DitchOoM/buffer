package com.ditchoom.buffer

// Eight hex characters in one Long, the first character in the highest byte. Every step works on all eight bytes at
// once; no byte carries into its neighbour because allHexDigits has ruled out bytes above 0x7F first.

private const val EACH = 0x0101010101010101L
private const val HIGH_BITS = 0x80L * EACH

/** Whether all eight bytes of [chars] are in '0'-'9', 'a'-'f' or 'A'-'F'. */
internal fun allHexDigits(chars: Long): Boolean {
    if (chars and HIGH_BITS != 0L) return false
    val lower = chars or (0x20 * EACH)
    // Adding 0x80 - x to a byte sets its high bit exactly when the byte is at least x.
    val digits = (chars + (0x80 - '0'.code) * EACH) and (chars + (0x80 - '9'.code - 1) * EACH).inv()
    val letters = (lower + (0x80 - 'a'.code) * EACH) and (lower + (0x80 - 'f'.code - 1) * EACH).inv()
    return (digits or letters) and HIGH_BITS == HIGH_BITS
}

/** The four bytes that eight hex characters (see [allHexDigits]) spell, the first in the highest byte. */
internal fun packHexDigits(chars: Long): Int {
    // A letter has bit 6 set and its low nibble is 1-6 for 10-15; a digit's low nibble is its value.
    val nibbles = (chars and (0x0F * EACH)) + ((chars ushr 6) and EACH) * 9
    val bytes = (nibbles or (nibbles ushr 4)) and 0x00FF00FF00FF00FFL
    val shorts = (bytes or (bytes ushr 8)) and 0x0000FFFF0000FFFFL
    return (shorts or (shorts ushr 16)).toInt()
}
