// Surrogate code units (0xD800..0xDFFF) and UTF-8 byte values are the subject under test.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Pins the lenient ([Utf8.Lenient]) [MutableDataBuffer.writeText] behavior for ill-formed UTF-16 input; the default is strict and throws.
 *
 * `NSString.dataUsingEncoding` returns `null` for any text containing an unpaired
 * surrogate (`allowLossyConversion` does not change this), which the previous `!!`
 * turned into a bare NPE. The fixed path substitutes U+FFFD for UTF-8 — matching
 * [ByteArrayBuffer], JS, WASM, and what [CharSequence.utf8Length] sizes — and throws
 * [IllegalArgumentException] for other charsets that cannot represent the text.
 */
class WriteStringUnpairedSurrogateTest {
    private val replacementBytes = byteArrayOf(0xEF.toByte(), 0xBF.toByte(), 0xBD.toByte())

    /** [BufferFactory.Default] allocates [MutableDataBuffer] on Apple — the Foundation-backed path under test. */
    private fun allocateNativeAppleBuffer(size: Int): PlatformBuffer = BufferFactory.Default.allocate(size.bytes)

    @Test
    fun loneHighSurrogateSubstitutesReplacementChar() {
        val buffer = allocateNativeAppleBuffer(16)
        buffer.writeText("\uD800", Utf8.Lenient)
        assertEquals(3, buffer.position(), "U+FFFD is three UTF-8 bytes")
        buffer.resetForRead()
        assertEquals(replacementBytes.toList(), buffer.readByteArray(3).toList())
    }

    @Test
    fun loneLowSurrogateSubstitutesReplacementChar() {
        val buffer = allocateNativeAppleBuffer(16)
        buffer.writeText("\uDC00", Utf8.Lenient)
        assertEquals(3, buffer.position())
    }

    @Test
    fun charAfterUnpairedHighSurrogateIsStillWritten() {
        val buffer = allocateNativeAppleBuffer(16)
        buffer.writeText("\uD800€", Utf8.Lenient)
        assertEquals(6, buffer.position(), "U+FFFD (3) + € (3)")
        assertEquals(Utf8.Lenient.size("\uD800€"), 6, "utf8Size must size exactly what was written")
    }

    @Test
    fun sliceWriteStringSubstitutesToo() {
        val buffer = allocateNativeAppleBuffer(16)
        val slice = buffer.slice()
        slice.writeText("\uD800A", Utf8.Lenient)
        assertEquals(4, slice.position(), "U+FFFD (3) + A (1)")
    }

    @Test
    fun validSurrogatePairStillEncodesViaFoundation() {
        val buffer = allocateNativeAppleBuffer(16)
        buffer.writeText("😀")
        assertEquals(4, buffer.position())
        buffer.resetForRead()
        assertEquals("😀", buffer.readText(4))
    }
}
