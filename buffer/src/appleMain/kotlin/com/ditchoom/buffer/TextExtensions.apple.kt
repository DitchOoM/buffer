package com.ditchoom.buffer

// EXPERIMENT: Apple dispatch to the classes' own (now non-virtual) text bodies.

internal actual fun ReadBuffer.readStringPlatform(
    length: Int,
    charset: Charset,
): String =
    when (this) {
        is MutableDataBuffer -> readStringImpl(length, charset)
        is MutableDataBufferSlice -> readStringImpl(length, charset)
        is NSDataBuffer -> readStringImpl(length, charset)
        is NSDataBufferSlice -> readStringImpl(length, charset)
        is ByteArrayBuffer -> readStringImpl(length, charset)
        else -> readStringCommon(length, charset)
    }

internal actual fun <D> ReadBuffer.readTextPlatform(
    length: Int,
    policy: TextPolicy<*, D>,
): D =
    when (this) {
        is MutableDataBuffer -> readTextImpl(length, policy)
        is MutableDataBufferSlice -> readTextImpl(length, policy)
        else -> readTextCommon(length, policy)
    }

internal actual fun WriteBuffer.writeStringPlatform(
    text: CharSequence,
    charset: Charset,
): WriteBuffer =
    when (this) {
        is MutableDataBuffer -> writeStringImpl(text, charset)
        is MutableDataBufferSlice -> writeStringImpl(text, charset)
        is ByteArrayBuffer -> writeStringImpl(text, charset)
        else -> writeStringCommon(text, charset)
    }

internal actual fun <W> WriteBuffer.writeTextPlatform(
    text: CharSequence,
    policy: TextPolicy<W, *>,
): W =
    when (this) {
        is MutableDataBuffer -> writeTextImpl(text, policy)
        is MutableDataBufferSlice -> writeTextImpl(text, policy)
        is ByteArrayBuffer -> writeTextImpl(text, policy)
        else -> writeTextCommon(text, policy)
    }
