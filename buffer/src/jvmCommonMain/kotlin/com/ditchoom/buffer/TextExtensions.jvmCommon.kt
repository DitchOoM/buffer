@file:JvmName("BufferText")

package com.ditchoom.buffer

// One class check, then BaseJvmBuffer's own UTF-8 body. C1 inlines up to 35 bytes of bytecode, 10% less per level, and
// a parameter's null check takes 6: the checks stay in the public function and the dispatch in a private one, which has
// none, so a text call costs C1 one real call, as the member it replaced did. Whatever is not a BaseJvmBuffer is out of line.

actual fun ReadBuffer.readString(length: Int): String = readStringJvm(length)

actual fun <D> ReadBuffer.readText(
    length: Int,
    policy: TextPolicy<*, D>,
): D = readTextJvm(length, policy)

actual fun WriteBuffer.writeString(text: CharSequence): WriteBuffer {
    writeStringJvm(text)
    return this
}

internal actual fun WriteBuffer.writeUtf8SubstitutingPlatform(text: CharSequence): Int {
    if (this is BaseJvmBuffer) return writeUtf8SubstitutingJvm(text)
    return writeUtf8SubstitutingWrapped(text)
}

private fun ReadBuffer.readStringJvm(length: Int): String {
    if (this is BaseJvmBuffer) return readUtf8StringJvm(length)
    return readStringWrapped(length)
}

private fun <D> ReadBuffer.readTextJvm(
    length: Int,
    policy: TextPolicy<*, D>,
): D {
    if (this is BaseJvmBuffer) return readUtf8TextJvm(length, policy)
    return readTextWrapped(length, policy)
}

private fun WriteBuffer.writeStringJvm(text: CharSequence) {
    if (this is BaseJvmBuffer) return writeUtf8StringJvm(text)
    writeStringWrapped(text)
}

// A wrapper resolves to the buffer it wraps; a receiver nothing claims takes the generic body.

private fun ReadBuffer.readStringWrapped(length: Int): String {
    val target = textTarget()
    return if (target === this) readUtf8StringCommon(length) else target.readString(length)
}

private fun <D> ReadBuffer.readTextWrapped(
    length: Int,
    policy: TextPolicy<*, D>,
): D {
    if (policy is CustomTextPolicy) return dispatchReadText(this, length, policy)
    val target = textTarget()
    return if (target === this) readTextCommon(length, policy) else target.readText(length, policy)
}

private fun WriteBuffer.writeStringWrapped(text: CharSequence) {
    val target = stringWriteTarget(text)
    if (target !== this) {
        target.writeString(text)
        return
    }
    writeUtf8SubstitutingFallback(text)
}

private fun WriteBuffer.writeUtf8SubstitutingWrapped(text: CharSequence): Int {
    val target = textWriteTarget(text)
    return if (target === this) writeUtf8SubstitutingFallback(text) else target.writeUtf8SubstitutingPlatform(text)
}
