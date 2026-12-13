package com.ditchoom.buffer.text

import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.CharacterCodingException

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

/**
 * NSString decoding through Foundation, split by pointer width: `appleLp64Main` implements it for
 * every 64-bit Apple target, `watchosArm64Main` for arm64_32.
 *
 * **This must stay an `expect`; do not collapse the actuals into one `appleMain` body.** The two
 * actuals differ only in `length.toULong()` vs `length.toUInt()`, which reads like pure duplication,
 * but `NSUInteger` is 32-bit on `watchosArm64` (arm64_32) and 64-bit on every other Apple target,
 * and `appleMain` compiles to a *single* shared metadata artifact spanning all of them. Referring to
 * `NSData.create` / `NSString.create` directly from `appleMain` fails
 * `compileAppleMainKotlinMetadata` with "The declaration is using numbers with different bit widths
 * in least two actual platforms" — and `kotlinx.cinterop.convert()` does not rescue it, because the
 * overloads themselves resolve per-target. The `expect` is what keeps `NSUInteger` out of the shared
 * compilation.
 *
 * Registering a new Apple target needs no edit here: `build.gradle.kts` routes targets into
 * `appleLp64Main` by Konan target, so a new one picks up the 64-bit actual unless it is another
 * arm64_32 — the only case that would need a third actual.
 */
internal expect fun decodeWithFoundation(
    data: ByteArray,
    offset: Int,
    length: Int,
    encoding: Long,
): String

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
