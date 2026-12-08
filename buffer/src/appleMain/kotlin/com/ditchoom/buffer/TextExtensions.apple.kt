package com.ditchoom.buffer

// One type check, then the concrete class's own UTF-8 body (a final call). A wrapper resolves to the
// buffer it wraps first; a receiver nothing here claims takes the generic body.

actual fun ReadBuffer.readString(length: Int): String =
    when (this) {
        is MutableDataBuffer -> readUtf8String(length)
        is MutableDataBufferSlice -> readUtf8String(length)
        is NSDataBuffer -> readUtf8String(length)
        is NSDataBufferSlice -> readUtf8String(length)
        is ByteArrayBuffer -> readUtf8String(length)
        else -> {
            val target = textTarget()
            if (target === this) readUtf8StringCommon(length) else target.readString(length)
        }
    }

actual fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D =
    when {
        policy is CustomTextPolicy -> dispatchReadText(this, length, policy)
        this is MutableDataBuffer -> readTextApple(length, policy)
        this is MutableDataBufferSlice -> readTextApple(length, policy)
        else -> {
            val target = textTarget()
            if (target === this) readTextCommon(length, policy) else target.readText(length, policy)
        }
    }

actual fun WriteBuffer.writeString(text: CharSequence): WriteBuffer {
    when (this) {
        is MutableDataBuffer -> writeUtf8String(text)
        is MutableDataBufferSlice -> writeUtf8String(text)
        is ByteArrayBuffer -> writeUtf8String(text)
        else -> {
            val target = stringWriteTarget(text)
            if (target === this) writeUtf8SubstitutingFallback(text) else target.writeString(text)
        }
    }
    return this
}

internal actual fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int =
    when (this) {
        is MutableDataBuffer -> writeUtf8Substituting(text)
        is MutableDataBufferSlice -> writeUtf8Substituting(text)
        is ByteArrayBuffer -> writeUtf8Substituting(text)
        else -> {
            val target = textWriteTarget(text)
            if (target === this) writeUtf8SubstitutingFallback(text) else target.writeUtf8SubstitutingPlatform(text)
        }
    }
