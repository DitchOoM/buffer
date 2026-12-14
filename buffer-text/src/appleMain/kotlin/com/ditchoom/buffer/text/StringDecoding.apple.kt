@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.BetaInteropApi::class)

package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.create

// Raw NSStringEncoding values (platform-agnostic, same numeric value everywhere)
// Using Long to avoid platform-specific type inference issues in metadata compilation
internal const val ENCODING_ASCII: Long = 1

// NSISOLatin1StringEncoding. (2 is NSNEXTSTEPStringEncoding, which maps 0x80..0xFF to other characters and rejects some bytes.)
internal const val ENCODING_ISO_LATIN1: Long = 5
internal const val ENCODING_UTF8: Long = 4
internal const val ENCODING_UTF16: Long = 10
internal const val ENCODING_UTF16_BE: Long = 0x90000100
internal const val ENCODING_UTF16_LE: Long = 0x94000100
internal const val ENCODING_UTF32: Long = 0x8c000100
internal const val ENCODING_UTF32_BE: Long = 0x98000100
internal const val ENCODING_UTF32_LE: Long = 0x9c000100

/**
 * Apple implementation of string decoding using NSString.
 * Supports a wide range of charsets via Foundation framework.
 */
internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    // For UTF-8, use Kotlin's built-in decoder for better performance
    if (charset == Charset.UTF8) {
        return bytes.decodeToString(offset, offset + length, throwOnInvalidSequence = true)
    }

    // Get the encoding value (platform-agnostic Long)
    val encodingValue: Long =
        when (charset) {
            Charset.UTF8 -> ENCODING_UTF8
            Charset.UTF16 -> ENCODING_UTF16
            Charset.UTF16BigEndian -> ENCODING_UTF16_BE
            Charset.UTF16LittleEndian -> ENCODING_UTF16_LE
            Charset.ASCII -> ENCODING_ASCII
            Charset.ISOLatin1 -> ENCODING_ISO_LATIN1
            Charset.UTF32 -> ENCODING_UTF32
            Charset.UTF32LittleEndian -> ENCODING_UTF32_LE
            Charset.UTF32BigEndian -> ENCODING_UTF32_BE
        }

    // Delegate to platform-specific implementation for Foundation API calls
    return decodeWithFoundation(bytes, offset, length, encodingValue)
        .afterFoundationDecode(charset, length)
}

/** NSString decoding through Foundation. Every Apple target is 64-bit, so `NSUInteger` is `ULong`. */
internal fun decodeWithFoundation(
    data: ByteArray,
    offset: Int,
    length: Int,
    encoding: Long,
): String {
    val nsData =
        data.usePinned { pinned ->
            NSData.create(bytes = pinned.addressOf(offset), length = length.toULong())
        }

    return NSString.create(nsData, encoding.toULong())?.toString()
        ?: throw IllegalArgumentException("Failed to decode bytes with encoding: $encoding")
}

/**
 * Foundation is lenient where the other platforms are not: it silently drops a byte above 0x7F when decoding US-ASCII
 * and keeps an unpaired surrogate when decoding UTF-16/32. This restores the contract every platform shares:
 * ill-formed ASCII is reported, and an unpaired surrogate is U+FFFD (the WHATWG decoders' result).
 *
 * @param byteLength the number of bytes that were decoded
 */
internal fun String.afterFoundationDecode(
    charset: Charset,
    byteLength: Int,
): String =
    when (charset) {
        Charset.ASCII -> {
            if (length != byteLength || any { it.code > ASCII_MAX }) throw CharacterCodingException("Malformed ASCII bytes")
            this
        }
        Charset.UTF16, Charset.UTF16BigEndian, Charset.UTF16LittleEndian ->
            // Foundation drops a trailing odd byte; it is one ill-formed unit, U+FFFD, in every other decoder.
            withUnpairedSurrogatesReplaced().let { if (byteLength % 2 == 1) it + "\uFFFD" else it }
        Charset.UTF32, Charset.UTF32BigEndian, Charset.UTF32LittleEndian ->
            withUnpairedSurrogatesReplaced().let { if (byteLength % 4 != 0) it + "\uFFFD" else it }
        else -> this
    }

private const val ASCII_MAX = 0x7F

private fun String.withUnpairedSurrogatesReplaced(): String {
    var i = 0
    var out: StringBuilder? = null
    while (i < length) {
        val c = this[i]
        val paired = c.isHighSurrogate() && i + 1 < length && this[i + 1].isLowSurrogate()
        when {
            paired -> {
                out?.append(c)?.append(this[i + 1])
                i += 2
                continue
            }
            c.isSurrogate() -> {
                if (out == null) out = StringBuilder(length).append(this, 0, i)
                out.append('\uFFFD')
            }
            else -> out?.append(c)
        }
        i++
    }
    return out?.toString() ?: this
}
