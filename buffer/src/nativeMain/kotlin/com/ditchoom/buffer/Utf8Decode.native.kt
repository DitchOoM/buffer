@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_utf8_decode_utf16
import com.ditchoom.buffer.cinterop.buf_utf8_decode_utf16_trusted
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

/**
 * Decodes the UTF-8 at [pointer] into [out] (at least [length] chars) in one native pass that also validates it, and
 * returns the char count, or -1 when the bytes are ill-formed. C at -O2 in simd.def, shared by every native target.
 */
internal fun decodeUtf8ToChars(
    pointer: CPointer<ByteVar>,
    length: Int,
    out: CharArray,
): Int =
    out.usePinned { pinned ->
        buf_utf8_decode_utf16(pointer.reinterpret(), length.convert(), pinned.addressOf(0).reinterpret()).toInt()
    }

/** The exact text of the UTF-8 bytes (a literal U+FFFD included), or null when they are ill-formed. */
internal fun decodeUtf8Fast(
    pointer: CPointer<ByteVar>,
    length: Int,
): String? {
    if (length == 0) return ""
    val chars = CharArray(length)
    val count = decodeUtf8ToChars(pointer, length, chars)
    return if (count < 0) null else chars.concatToString(0, count)
}

/**
 * The text of [length] bytes a [Utf8Checked] covers: decode only, no validation, one pass. Bounds stay inside the range
 * whatever the bytes hold (see `buf_utf8_decode_utf16_trusted`).
 */
internal fun decodeUtf8Trusted(
    pointer: CPointer<ByteVar>,
    length: Int,
): String {
    if (length == 0) return ""
    val chars = CharArray(length)
    val count =
        chars.usePinned { pinned ->
            buf_utf8_decode_utf16_trusted(pointer.reinterpret(), length.convert(), pinned.addressOf(0).reinterpret()).toInt()
        }
    return chars.concatToString(0, count)
}

/**
 * The text of [length] proven bytes, by the fastest kernel measured per target: the trusted C decode on Apple, one
 * validating simdutf pass on Linux (where AVX2 beats the scalar C by 2-6x on non-ASCII). Null when the bytes changed
 * after the proof and the platform kernel refused them, so the caller re-decodes under the reference.
 */
internal expect fun decodeProvenUtf8(
    pointer: CPointer<ByteVar>,
    length: Int,
): String?
