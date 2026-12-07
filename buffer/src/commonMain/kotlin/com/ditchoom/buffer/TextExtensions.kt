package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ChainedWriteBuffer

// EXPERIMENT (K/N size only): text leaves the ReadBuffer/WriteBuffer vtables; one dispatch per call.

fun ReadBuffer.readString(
    length: Int,
    charset: Charset = Charset.UTF8,
): String = readStringPlatform(length, charset)

fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D = readTextPlatform(length, policy)

fun WriteBuffer.writeString(
    text: CharSequence,
    charset: Charset = Charset.UTF8,
): WriteBuffer =
    when (this) {
        is ChainedWriteBuffer -> writeStringImpl(text, charset)
        is CountingWriteBuffer -> writeStringImpl(text, charset)
        else -> writeStringPlatform(text, charset)
    }

fun <W> WriteBuffer.writeText(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W =
    when (this) {
        is ChainedWriteBuffer -> writeTextImpl(text, policy)
        else -> writeTextPlatform(text, policy)
    }

internal expect fun ReadBuffer.readStringPlatform(
    length: Int,
    charset: Charset,
): String

internal expect fun <D> ReadBuffer.readTextPlatform(
    length: Int,
    policy: TextPolicy<*, D>,
): D

internal expect fun WriteBuffer.writeStringPlatform(
    text: CharSequence,
    charset: Charset,
): WriteBuffer

internal expect fun <W> WriteBuffer.writeTextPlatform(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W

internal fun <D> ReadBuffer.readTextCommon(
    length: Int,
    policy: TextPolicy<*, D>,
): D = dispatchReadText(this, length, policy)

internal fun <W> WriteBuffer.writeTextCommon(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W =
    dispatchWriteText(text, policy) { t ->
        val bytes = Utf8TextEncoder.encodeSubstituting(t)
        writeBytes(bytes)
        bytes.size
    }

internal fun ReadBuffer.readStringCommon(
    length: Int,
    charset: Charset,
): String {
    if (charset != Charset.UTF8) throw UnsupportedOperationException("experiment: $charset")
    return readByteArray(length).decodeToString()
}

internal fun WriteBuffer.writeStringCommon(
    text: CharSequence,
    charset: Charset,
): WriteBuffer {
    if (charset != Charset.UTF8) throw UnsupportedOperationException("experiment: $charset")
    return writeBytes(text.toString().encodeToByteArray())
}
