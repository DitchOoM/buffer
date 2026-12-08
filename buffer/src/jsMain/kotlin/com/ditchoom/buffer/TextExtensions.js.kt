package com.ditchoom.buffer

import org.khronos.webgl.Int8Array

// One type check, then the concrete class's own UTF-8 body. A wrapper resolves to the buffer it wraps
// first; a receiver nothing here claims takes the generic body.

actual fun ReadBuffer.readString(length: Int): String =
    when (this) {
        is JsBuffer -> readUtf8String(length)
        else -> {
            val target = textTarget()
            if (target === this) readForeignUtf8(length) else target.readString(length)
        }
    }

actual fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D {
    if (policy is CustomTextPolicy) return dispatchReadText(this, length, policy)
    val target = textTarget()
    return if (target === this) readTextCommon(length, policy) else target.readText(length, policy)
}

actual fun WriteBuffer.writeString(text: CharSequence): WriteBuffer {
    when (this) {
        is JsBuffer -> writeUtf8String(text)
        else -> {
            val target = stringWriteTarget(text)
            if (target === this) writeForeignUtf8(text) else target.writeString(text)
        }
    }
    return this
}

internal actual fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int =
    when (this) {
        is JsBuffer -> writeUtf8Substituting(text)
        else -> {
            val target = textWriteTarget(text)
            if (target === this) writeForeignUtf8(text) else target.writeUtf8SubstitutingPlatform(text)
        }
    }

// A reader or writer this platform does not know, copied through a JS typed array and the engine's own codec:
// the generic path would link a second UTF-8 codec into every program that only ever uses the buffers here.

private fun ReadBuffer.readForeignUtf8(length: Int): String {
    if (length < 0 || remaining() < length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
        )
    }
    val start = position()
    val staged = Int8Array(length)
    for (i in 0 until length) staged.asDynamic()[i] = readByte()
    try {
        return JsBuffer(staged).readUtf8String(length)
    } catch (e: Throwable) {
        position(start)
        throw e
    }
}

private fun WriteBuffer.writeForeignUtf8(text: CharSequence): Int {
    val sunk = writeUtf8Sinks(text)
    if (sunk >= 0) return sunk
    val staged = JsBuffer(Int8Array(text.length * 3))
    val written = staged.writeUtf8Substituting(text)
    for (i in 0 until written) writeByte(staged.buffer.asDynamic()[i].unsafeCast<Byte>())
    return written
}
