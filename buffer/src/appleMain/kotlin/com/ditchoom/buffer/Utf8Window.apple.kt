@file:OptIn(
    kotlinx.cinterop.ExperimentalForeignApi::class,
    kotlinx.cinterop.BetaInteropApi::class,
    kotlinx.cinterop.UnsafeNumber::class,
)

package com.ditchoom.buffer

import com.ditchoom.buffer.cinterop.buf_utf8_decode_utf16
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned

/** Windows this short are cheaper through Kotlin's own decoder than through a pinned native call. */
internal const val NATIVE_DECODE_MIN_BYTES = 48

/**
 * Decodes [length] bytes at [pointer] as UTF-8 under [policy]. The caller moves its position only when this returns, so
 * [consume] runs exactly when the text is taken, so a policy that rejects leaves the buffer untouched.
 *
 * CoreFoundation is not an exact decoder (it drops a leading BOM and substitutes some ill-formed input), so it is not
 * used. A native pass ([decodeUtf8ToChars], C at -O2 in simd.def) decodes and validates in one go, so exactness costs
 * nothing extra. Short windows and anything ill-formed go to Kotlin's strict decoder, and what that
 * rejects to the reference decoder, which is the one authority for U+FFFD placement and offsets.
 */
internal inline fun <D> decodeUtf8Window(
    pointer: CPointer<ByteVar>,
    length: Int,
    policy: TextPolicy<*, D>,
    consume: () -> Unit,
): D {
    if (length >= NATIVE_DECODE_MIN_BYTES) {
        val text = decodeUtf8Fast(pointer, length)
        if (text != null) {
            consume()
            return policy.decoded(text)
        }
    }
    @Suppress("NoByteArrayInProd") // Kotlin/Native's UTF-8 decoder takes a ByteArray: one memcpy at the platform edge
    val bytes = pointer.readBytes(length)
    val value =
        try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (
            @Suppress("SwallowedException") e: CharacterCodingException,
        ) {
            null
        }
    if (value != null) {
        consume()
        return policy.decoded(value)
    }
    val offset = Utf8TextDecoder.firstMalformedOffset(bytes, 0, length)
    return if (offset == Utf8TextDecoder.WELL_FORMED || policy === Utf8.Lenient) {
        consume()
        policy.decoded(Utf8TextDecoder.decodeSubstituting(bytes, 0, length))
    } else {
        policy.malformedRead(offset)
    }
}

/**
 * Decodes the UTF-8 at [pointer] into [out] (at least [length] chars) in one native pass that also validates it, and
 * returns the char count, or -1 when the bytes are ill-formed.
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
    val chars = CharArray(length)
    val count = decodeUtf8ToChars(pointer, length, chars)
    return if (count < 0) null else chars.concatToString(0, count)
}

/**
 * The exact text of the UTF-8 at [pointer] (a leading BOM and a literal U+FFFD are text), or CharacterCodingException
 * when the bytes are ill-formed. Foundation is not used: it drops a BOM and substitutes some ill-formed input.
 */
internal fun decodeUtf8Exact(
    pointer: CPointer<ByteVar>,
    length: Int,
): String {
    if (length >= NATIVE_DECODE_MIN_BYTES) decodeUtf8Fast(pointer, length)?.let { return it }
    @Suppress("NoByteArrayInProd") // Kotlin/Native's UTF-8 decoder takes a ByteArray: one memcpy at the platform edge
    return pointer.readBytes(length).decodeToString(throwOnInvalidSequence = true)
}
