package com.ditchoom.buffer

import org.khronos.webgl.Int8Array
import org.khronos.webgl.Uint8Array

/**
 * JavaScript implementation using TextDecoder with stream mode.
 *
 * ## Thread Safety
 *
 * StreamingStringDecoder is NOT thread-safe. Use one instance per stream/thread.
 *
 * ## Implementation
 *
 * Uses the browser's native TextDecoder API with `stream: true` option,
 * which automatically handles incomplete multi-byte sequences across chunks.
 */
private const val DECODE_CHUNK_SIZE = 32 * 1024
private const val ASCII_MAX = 0x7F
private const val HEX_RADIX = 16

private class JsStreamingStringDecoder(
    private val config: StreamingStringDecoderConfig,
) : StreamingStringDecoder {
    private val encoding =
        when (config.charset) {
            Charset.UTF8 -> "utf-8"
            // "utf-16" is UTF-16LE to WHATWG, with no BOM detection: FE FF 00 41 would decode to garbage. readText
            // does not offer this charset on JS either, so refuse it here instead of corrupting.
            Charset.UTF16 -> throw UnsupportedOperationException(
                "Charset UTF16 (BOM detecting) is not supported in JS; use UTF16BigEndian or UTF16LittleEndian",
            )
            Charset.UTF16BigEndian -> "utf-16be"
            Charset.UTF16LittleEndian -> "utf-16le"
            Charset.ASCII -> "ascii"
            Charset.ISOLatin1 -> "iso-8859-1"
            else -> throw UnsupportedOperationException("Charset ${config.charset} not supported in JS")
        }

    private val fatal = config.onMalformedInput == DecoderErrorAction.REPORT

    private val decoder: dynamic = createTextDecoder(encoding, fatal)

    // Parameters are referenced by name inside the js(...) template, which detekt cannot see.
    @Suppress("UnusedParameter")
    private fun createTextDecoder(
        encoding: String,
        fatal: Boolean,
    ): dynamic = js("new TextDecoder(encoding, { fatal: fatal, ignoreBOM: true })")

    // WHATWG labels "ascii" and "iso-8859-1" are windows-1252 (bytes 0x80..0x9F become '€' and friends), so those two
    // charsets are a byte-to-char map done here, not by TextDecoder.
    private val singleByte = config.charset == Charset.ASCII || config.charset == Charset.ISOLatin1

    override fun decode(
        buffer: ReadBuffer,
        destination: Appendable,
    ): Int {
        val remaining = buffer.remaining()
        if (remaining == 0) return 0
        if (singleByte) return decodeSingleByte(buffer, remaining, destination)

        val startPos = buffer.position()
        var totalChars = 0
        try {
            var offset = 0
            while (offset < remaining) {
                val chunkSize = minOf(DECODE_CHUNK_SIZE, remaining - offset)
                val uint8Array = getUint8ArrayChunk(buffer, startPos + offset, chunkSize)
                val result: String = decoder.decode(uint8Array, js("{ stream: true }"))
                destination.append(result)
                totalChars += result.length
                offset += chunkSize
            }
            // TextDecoder surfaces decode failures as arbitrary JS errors (Throwable on Kotlin/JS).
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
        var chars = 0
        // per-byte: a single-byte charset has no bulk widening call here
        for (i in 0 until remaining) {
            val b = buffer.get(start + i).toInt() and Utf8Wire.BYTE_MASK
            if (ascii && b > ASCII_MAX) {
                if (config.onMalformedInput == DecoderErrorAction.REPORT) {
                    buffer.position(start + remaining)
                    throw CharacterDecodingException("byte 0x${b.toString(HEX_RADIX)} is not US-ASCII", start + i)
                }
                destination.append('\uFFFD')
            } else {
                destination.append(b.toChar())
            }
            chars++
        }
        buffer.position(start + remaining)
        return chars
    }

    private fun getUint8ArrayChunk(
        buffer: ReadBuffer,
        offset: Int,
        length: Int,
    ): Uint8Array {
        val actual = buffer.unwrapFully()
        if (actual is JsBuffer) {
            val int8Array = actual.buffer
            return Uint8Array(int8Array.buffer, int8Array.byteOffset + offset, length)
        }

        val savedPos = buffer.position()
        buffer.position(offset)
        val bytes = buffer.readByteArray(length)
        buffer.position(savedPos)
        val own = bytes.unsafeCast<Int8Array>()
        return Uint8Array(own.buffer, own.byteOffset, own.length)
    }

    override fun finish(destination: Appendable): Int =
        try {
            // Call decode with stream: false to flush any pending bytes
            val result: String = decoder.decode(js("undefined"), js("{ stream: false }"))
            if (result.isNotEmpty()) {
                destination.append(result)
            }
            result.length
            // TextDecoder surfaces flush failures as arbitrary JS errors (Throwable on Kotlin/JS).
        } catch (
            @Suppress("TooGenericExceptionCaught") e: Throwable,
        ) {
            handleError(destination, e)
        }

    override fun reset() {
        // TextDecoder doesn't have a reset method, but calling decode with stream: false
        // and undefined input effectively resets it
        try {
            decoder.decode(js("undefined"), js("{ stream: false }"))
        } catch (_: Throwable) {
            // Ignore errors during reset
        }
    }

    override fun close() {
        // Nothing to close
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
actual fun StreamingStringDecoder(config: StreamingStringDecoderConfig): StreamingStringDecoder = JsStreamingStringDecoder(config)
