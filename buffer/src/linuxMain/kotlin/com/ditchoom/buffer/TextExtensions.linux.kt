package com.ditchoom.buffer

// One type check, then the concrete class's own UTF-8 body (a final call). A wrapper resolves to the
// buffer it wraps first; a receiver nothing here claims takes the generic body.

actual fun ReadBuffer.readString(length: Int): String =
    when (this) {
        is NativeBuffer -> readUtf8String(length)
        is NativeBufferSlice -> readUtf8String(length)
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
        this is NativeBuffer -> readTextNative(length, policy)
        this is NativeBufferSlice -> readTextNative(length, policy)
        else -> {
            val target = textTarget()
            if (target === this) readTextCommon(length, policy) else target.readText(length, policy)
        }
    }

actual fun WriteBuffer.writeString(text: CharSequence): WriteBuffer {
    when (this) {
        is NativeBuffer -> writeUtf8String(text)
        is NativeBufferSlice -> writeUtf8String(text)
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
        is NativeBuffer -> writeUtf8Substituting(text)
        is NativeBufferSlice -> writeUtf8Substituting(text)
        is ByteArrayBuffer -> writeUtf8Substituting(text)
        else -> {
            val target = textWriteTarget(text)
            if (target === this) writeUtf8SubstitutingFallback(text) else target.writeUtf8SubstitutingPlatform(text)
        }
    }
