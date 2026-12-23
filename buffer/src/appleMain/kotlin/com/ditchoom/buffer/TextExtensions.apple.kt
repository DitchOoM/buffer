package com.ditchoom.buffer

// One type check, then the concrete class's own UTF-8 body (a final call). A wrapper resolves to the
// buffer it wraps first; a receiver nothing here claims takes the generic body.

actual fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D =
    when {
        policy is CustomTextPolicy -> dispatchReadText(this, length, policy)
        this is MutableDataBuffer -> readTextApple(length, policy)
        this is MutableDataBufferSlice -> readTextApple(length, policy)
        this is ByteArrayBuffer -> readTextOverRawMemory(length, policy)
        else -> {
            val target = textTarget()
            if (target === this) readTextCommon(length, policy) else target.readText(length, policy)
        }
    }

internal actual fun WriteBuffer.writeUtf8StrictPlatform(text: CharSequence): Int =
    when (this) {
        is MutableDataBuffer -> writeUtf8Strict(text)
        is MutableDataBufferSlice -> writeUtf8Strict(text)
        is ByteArrayBuffer -> writeUtf8Strict(text)
        else -> {
            val target = textWriteTarget(text)
            if (target === this) writeUtf8StrictFallback(text) else target.writeUtf8StrictPlatform(text)
        }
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
