@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package com.ditchoom.buffer

import kotlin.wasm.unsafe.WebAssembly
import kotlin.wasm.unsafe.wasmMemory

// WasmJS implementation using TextDecoder with stream mode via JS interop.
//
// Thread Safety: StreamingStringDecoder is NOT thread-safe. Use one instance per stream/thread.
//
// Uses the browser's native TextDecoder API with `stream: true` option.
// - LinearBuffer: zero-copy decode via Uint8Array view on wasmMemory.buffer
// - Other buffers: bulk copy to linear memory scratch space, then decode (single JS call)

/** Create a streaming TextDecoder instance. Returns an opaque handle to the decoder. */
@JsFun(
    """
(encoding, fatal) => {
    return new TextDecoder(encoding, { fatal: fatal, ignoreBOM: true });
}
""",
)
private external fun createDecoder(
    encoding: JsString,
    fatal: JsBoolean,
): JsAny

/**
 * Decode bytes from WASM linear memory using a streaming decoder.
 * Zero-copy: creates a Uint8Array view directly on wasmMemory.buffer.
 */
@JsFun(
    """
(memory, decoder, offset, length, stream) => {
    const bytes = new Uint8Array(memory.buffer, offset, length);
    return decoder.decode(bytes, { stream: stream });
}
""",
)
private external fun decodeStreamLinear(
    memory: WebAssembly.Memory,
    decoder: JsAny,
    offset: Int,
    length: Int,
    stream: JsBoolean,
): JsString

/**
 * Finish decoding and flush any pending bytes.
 */
@JsFun(
    """
(decoder) => {
    return decoder.decode(new Uint8Array(0), { stream: false });
}
""",
)
private external fun finishDecode(decoder: JsAny): JsString

private const val DECODE_CHUNK_SIZE = 32 * 1024

private class WasmJsStreamingStringDecoder(
    private val config: StreamingStringDecoderConfig,
) : StreamingStringDecoder {
    private val encoding =
        when (config.charset) {
            Charset.UTF8 -> "utf-8"
            // "utf-16" is UTF-16LE to WHATWG with no BOM detection, so a BOM-led stream would decode to garbage.
            Charset.UTF16 -> throw UnsupportedOperationException(UTF16_BOM_UNSUPPORTED)
            Charset.UTF16BigEndian -> "utf-16be"
            Charset.UTF16LittleEndian -> "utf-16le"
            Charset.ASCII -> "ascii"
            Charset.ISOLatin1 -> "iso-8859-1"
            else -> throw UnsupportedOperationException("Charset ${config.charset} not supported in WasmJS")
        }

    // WHATWG labels "ascii" and "iso-8859-1" are windows-1252, so those two are a byte-to-char map done here.
    private val singleByte = config.charset == Charset.ASCII || config.charset == Charset.ISOLatin1

    private val fatal = config.onMalformedInput == DecoderErrorAction.REPORT
    private val decoder = createDecoder(encoding.toJsString(), fatal.toJsBoolean())

    /** Lazy scratch region in linear memory for non-LinearBuffer decoding. */
    private var scratchOffset: Int = -1

    private fun ensureScratch(): Int {
        if (scratchOffset == -1) {
            scratchOffset = LinearMemoryAllocator.allocateOffset(DECODE_CHUNK_SIZE)
        }
        return scratchOffset
    }

    override fun decode(
        buffer: ReadBuffer,
        destination: Appendable,
    ): Int {
        val remaining = buffer.remaining()
        if (remaining == 0) return 0
        if (singleByte) return decodeSingleByte(buffer, remaining, destination)

        val startPos = buffer.position()
        var totalChars = 0
        var offset = 0
        try {
            while (offset < remaining) {
                val chunkSize = minOf(DECODE_CHUNK_SIZE, remaining - offset)
                val result = decodeChunk(buffer, startPos + offset, chunkSize)
                destination.append(result)
                totalChars += result.length
                offset += chunkSize
            }
            // TextDecoder surfaces decode failures as arbitrary JS errors (Throwable on Wasm/JS).
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable,
        ) {
            totalChars += handleError(destination, e)
        } finally {
            buffer.position(startPos + remaining)
        }
        return totalChars
    }

    private fun decodeSingleByte(
        buffer: ReadBuffer,
        remaining: Int,
        destination: Appendable,
    ): Int {
        val ascii = config.charset == Charset.ASCII
        val start = buffer.position()
        // per-byte: a single-byte charset has no bulk widening call here
        for (i in 0 until remaining) {
            val b = buffer.get(start + i).toInt() and BufferConstants.BYTE_MASK
            if (ascii && b > ASCII_MAX) {
                if (config.onMalformedInput == DecoderErrorAction.REPORT) {
                    buffer.position(start + remaining)
                    throw CharacterDecodingException("byte 0x${b.toString(HEX_RADIX)} is not US-ASCII", start + i)
                }
                destination.append('\uFFFD')
            } else {
                destination.append(b.toChar())
            }
        }
        buffer.position(start + remaining)
        return remaining
    }

    private fun decodeChunk(
        buffer: ReadBuffer,
        absoluteOffset: Int,
        length: Int,
    ): String {
        val actual = buffer.unwrapFully()
        if (actual is LinearBuffer) {
            return decodeStreamLinear(
                wasmMemory,
                decoder,
                actual.baseOffset + absoluteOffset,
                length,
                true.toJsBoolean(),
            ).toString()
        }

        // Single bulk copy: backing array → linear memory scratch, then decode.
        // ManagedMemoryAccess gives direct access to ByteArrayBuffer.data (no copy).
        // copyMemoryFromArray uses WASM i32 stores (no JS boundary crossings).
        val managed = actual.managedMemoryAccess
        if (managed != null) {
            val scratch = ensureScratch()
            UnsafeMemory.copyMemoryFromArray(
                managed.backingArray,
                managed.arrayOffset + absoluteOffset,
                scratch.toLong(),
                length,
            )
            return decodeStreamLinear(wasmMemory, decoder, scratch, length, true.toJsBoolean()).toString()
        }

        // Final fallback for unknown buffer types
        val savedPos = buffer.position()
        buffer.position(absoluteOffset)
        val bytes = buffer.readByteArray(length)
        buffer.position(savedPos)
        val scratch = ensureScratch()
        UnsafeMemory.copyMemoryFromArray(bytes, 0, scratch.toLong(), length)
        return decodeStreamLinear(wasmMemory, decoder, scratch, length, true.toJsBoolean()).toString()
    }

    override fun finish(destination: Appendable): Int =
        try {
            val result = finishDecode(decoder).toString()
            if (result.isNotEmpty()) {
                destination.append(result)
            }
            result.length
            // TextDecoder surfaces flush failures as arbitrary JS errors (Throwable on Wasm/JS).
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable,
        ) {
            handleError(destination, e)
        }

    override fun reset() {
        // Flush the decoder to reset its state
        try {
            finishDecode(decoder)
        } catch (_: Throwable) {
            // Ignore errors during reset
        }
    }

    override fun close() {
        // Nothing to close - decoder is GC'd
    }

    private fun handleError(
        destination: Appendable,
        e: Throwable,
    ): Int =
        when (config.onMalformedInput) {
            DecoderErrorAction.REPORT -> throw CharacterDecodingException(e.message ?: "Decoding error")
            DecoderErrorAction.REPLACE -> {
                destination.append('\uFFFD')
                1
            }
        }
}

// ktlint (no .editorconfig) collapses this expression body onto one line, so it cannot be wrapped.
@Suppress("MaxLineLength")
actual fun StreamingStringDecoder(config: StreamingStringDecoderConfig): StreamingStringDecoder = WasmJsStreamingStringDecoder(config)

internal const val ASCII_MAX = 0x7F
internal const val HEX_RADIX = 16

internal const val UTF16_BOM_UNSUPPORTED =
    "Charset UTF16 (BOM detecting) is not supported in WasmJS; use UTF16BigEndian or UTF16LittleEndian"

/**
 * ISO-8859-1 (every byte is the code point of the same number) or US-ASCII (a byte above 0x7F is an error).
 * WHATWG maps the labels "ascii" and "iso-8859-1" to windows-1252, which turns bytes 0x80..0x9F into characters
 * ('\u20AC', ...) instead of U+0080..U+009F or an error, so these two are a byte-to-char map done here and
 * TextDecoder is used only for the encodings it implements as named.
 */
internal inline fun singleByteToString(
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
