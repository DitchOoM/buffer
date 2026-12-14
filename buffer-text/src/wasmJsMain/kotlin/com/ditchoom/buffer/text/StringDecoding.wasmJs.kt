@file:OptIn(ExperimentalWasmJsInterop::class)

package com.ditchoom.buffer.text

import com.ditchoom.buffer.CharacterDecodingException
import com.ditchoom.buffer.Charset
import kotlin.js.ExperimentalWasmJsInterop

/**
 * Decode bytes to a string using the specified encoding.
 * Uses getInt callback to fill Uint8Array 4 bytes at a time — 4x fewer WASM→JS crossings.
 *
 * Note: In Kotlin/WASM, ByteArray lives in the WasmGC heap (separate from linear memory),
 * so we cannot directly cast to Uint8Array like in Kotlin/JS. A copy is required.
 */
@JsFun(
    """
(size, getInt, encoding) => {
    const bytes = new Uint8Array(size);
    const fullInts = size >>> 2;
    for (let i = 0; i < fullInts; i++) {
        const v = getInt(i);
        const off = i << 2;
        bytes[off] = v & 0xFF;
        bytes[off + 1] = (v >>> 8) & 0xFF;
        bytes[off + 2] = (v >>> 16) & 0xFF;
        bytes[off + 3] = (v >>> 24) & 0xFF;
    }
    const tailStart = fullInts << 2;
    if (tailStart < size) {
        const v = getInt(fullInts);
        for (let j = 0; j < size - tailStart; j++) {
            bytes[tailStart + j] = (v >>> (j << 3)) & 0xFF;
        }
    }
    const decoder = new TextDecoder(encoding, { fatal: true, ignoreBOM: true });
    return decoder.decode(bytes);
}
""",
)
private external fun decodeWithIntCallback(
    size: Int,
    getInt: (Int) -> Int,
    encoding: JsString,
): JsString

private const val ASCII_MAX = 0x7F
private const val HEX_RADIX = 16

private const val UTF16_BOM_UNSUPPORTED =
    "Charset UTF16 (BOM detecting) is not supported in WasmJS; use UTF16BigEndian or UTF16LittleEndian"

/**
 * ISO-8859-1 (every byte is the code point of the same number) or US-ASCII (a byte above 0x7F is an error).
 * WHATWG maps the labels "ascii" and "iso-8859-1" to windows-1252, which turns bytes 0x80..0x9F into characters
 * ('\u20AC', ...) instead of U+0080..U+009F or an error, so these two are a byte-to-char map done here and
 * TextDecoder is used only for the encodings it implements as named.
 */
private inline fun singleByteToString(
    length: Int,
    latin1: Boolean,
    byteAt: (Int) -> Int,
): String {
    val chars = CharArray(length)
    for (i in 0 until length) {
        val b = byteAt(i)
        if (!latin1 && b > ASCII_MAX) {
            throw CharacterDecodingException("byte 0x${b.toString(HEX_RADIX)} at offset $i is not US-ASCII", i)
        }
        chars[i] = b.toChar()
    }
    return chars.concatToString()
}

internal actual fun decodeBytes(
    bytes: ByteArray,
    offset: Int,
    length: Int,
    charset: Charset,
): String {
    val startIndex = offset
    val endIndex = offset + length
    // For UTF-8, use Kotlin's built-in decoder (faster, no JS interop needed)
    if (charset == Charset.UTF8) {
        return bytes.decodeToString(startIndex, endIndex, throwOnInvalidSequence = true)
    }

    if (charset == Charset.ASCII || charset == Charset.ISOLatin1) {
        return singleByteToString(endIndex - startIndex, charset == Charset.ISOLatin1) { bytes[startIndex + it].toInt() and BYTE_MASK }
    }

    val encoding =
        when (charset) {
            Charset.UTF8 -> "utf-8"
            Charset.UTF16 -> throw UnsupportedOperationException(UTF16_BOM_UNSUPPORTED)
            Charset.UTF16BigEndian -> "utf-16be"
            Charset.UTF16LittleEndian -> "utf-16le"
            Charset.ASCII -> "ascii"
            Charset.ISOLatin1 -> "iso-8859-1"
            Charset.UTF32,
            Charset.UTF32LittleEndian,
            Charset.UTF32BigEndian,
            -> throw UnsupportedOperationException("UTF-32 charsets are not supported by TextDecoder")
        }

    return decodeWithIntCallback(
        length,
        { intIndex ->
            val byteIndex = startIndex + (intIndex shl 2)
            val remainingBytes = length - (intIndex shl 2)
            if (remainingBytes >= Int.SIZE_BYTES) {
                (bytes[byteIndex].toInt() and BYTE_MASK) or
                    ((bytes[byteIndex + 1].toInt() and BYTE_MASK) shl BYTE_1_SHIFT) or
                    ((bytes[byteIndex + 2].toInt() and BYTE_MASK) shl BYTE_2_SHIFT) or
                    ((bytes[byteIndex + WORD_BYTE_3].toInt() and BYTE_MASK) shl BYTE_3_SHIFT)
            } else {
                var v = 0
                for (j in 0 until remainingBytes) {
                    v = v or ((bytes[byteIndex + j].toInt() and BYTE_MASK) shl (j * Byte.SIZE_BITS))
                }
                v
            }
        },
        encoding.toJsString(),
    ).toString()
}

internal actual fun encodeText(
    text: CharSequence,
    charset: Charset,
): ByteArray =
    when (charset) {
        Charset.UTF8 -> text.toString().encodeToByteArray()
        else -> throw UnsupportedOperationException("Unable to encode in $charset. Must use Charset.UTF8")
    }

private const val BYTE_MASK = 0xFF
private const val BYTE_1_SHIFT = 8
private const val BYTE_2_SHIFT = 16
private const val BYTE_3_SHIFT = 24
private const val WORD_BYTE_3 = 3
