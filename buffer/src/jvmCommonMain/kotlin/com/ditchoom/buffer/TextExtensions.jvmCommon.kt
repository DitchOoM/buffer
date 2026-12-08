package com.ditchoom.buffer

// The UTF-8 bodies live on BaseJvmBuffer as final (non-virtual) members; one class check picks them.
// A wrapper (pooled buffer, slice) resolves to the buffer it wraps first, so its freed-buffer check still runs.

private fun ReadBuffer.jvmTarget(): BaseJvmBuffer? = this as? BaseJvmBuffer ?: (textTarget() as? BaseJvmBuffer)

private fun WriteBuffer.jvmWriteTarget(): BaseJvmBuffer? = this as? BaseJvmBuffer ?: (textWriteTarget() as? BaseJvmBuffer)

internal actual fun ReadBuffer.readUtf8StringPlatform(length: Int): String {
    val jvm = jvmTarget() ?: return readUtf8StringCommon(length)
    return jvm.readUtf8StringJvm(length)
}

internal actual fun <D> ReadBuffer.readTextPlatform(
    length: Int,
    policy: TextPolicy<*, D>,
): D {
    val jvm = jvmTarget() ?: return readTextCommon(length, policy)
    return jvm.readTextJvm(length, policy)
}

internal actual fun WriteBuffer.writeUtf8StringPlatform(text: CharSequence) {
    val jvm = jvmWriteTarget()
    if (jvm == null) {
        writeUtf8SubstitutingFallback(text)
    } else {
        jvm.writeUtf8StringJvm(text)
    }
}

internal actual fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int {
    val jvm = jvmWriteTarget() ?: return writeUtf8SubstitutingFallback(text)
    return jvm.writeUtf8SubstitutingJvm(text)
}
