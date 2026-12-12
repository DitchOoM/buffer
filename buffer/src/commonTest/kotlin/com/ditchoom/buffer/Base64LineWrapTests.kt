package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Line-wrapped Base64 equals the unbroken encoding cut into lines, for every length around a line, on every factory. */
class Base64LineWrapTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun encode(
        factory: BufferFactory,
        input: ByteArray,
        urlSafe: Boolean,
        padded: Boolean,
        lineLength: Int,
        separator: String,
    ): String {
        val source = factory.allocate(maxOf(input.size, 1).bytes)
        val size = base64EncodedLength(input.size, padded, lineLength, separator.length)
        val dest = factory.allocate(size.bytes)
        try {
            for (b in input) source.writeByte(b)
            source.resetForRead()
            source.encodeBase64Into(dest, urlSafe, padded, lineLength, separator)
            assertEquals(size, dest.position(), "output length matches base64EncodedLength")
            dest.resetForRead()
            return dest.readString(dest.remaining())
        } finally {
            source.freeNativeMemory()
            dest.freeNativeMemory()
        }
    }

    private fun wrapped(
        unbroken: String,
        lineLength: Int,
        separator: String,
    ): String = unbroken.chunked(lineLength).joinToString(separator)

    @Test
    fun matchesTheUnbrokenEncodingCutIntoLines() {
        for ((name, factory) in factories) {
            for (lineLength in listOf(4, 8, 64, 76)) {
                for (separator in listOf("\n", "\r\n")) {
                    for (size in listOf(0, 1, 2, 3, 45, 47, 48, 49, 50, 56, 57, 58, 150, 1000)) {
                        for ((urlSafe, padded) in listOf(false to true, true to false, false to false)) {
                            val input = ByteArray(size) { (it * 31 + 7).toByte() }
                            val plain = encode(factory, input, urlSafe, padded, 0, "\n")
                            val got = encode(factory, input, urlSafe, padded, lineLength, separator)
                            assertEquals(
                                wrapped(plain, lineLength, separator),
                                got,
                                "$name line=$lineLength sep=${separator.length} size=$size urlSafe=$urlSafe padded=$padded",
                            )
                        }
                    }
                }
            }
        }
    }

    @Test
    fun theSixtyFourColumnPemShapeHasNoTrailingSeparator() {
        val input = ByteArray(100) { it.toByte() }
        val out = encode(BufferFactory.managed(), input, urlSafe = false, padded = true, lineLength = 64, separator = "\n")
        val lines = out.split("\n")
        assertEquals(listOf(64, 64, 8), lines.map { it.length })
        assertEquals(false, out.endsWith("\n"))
    }

    @Test
    fun aBadLineLengthOrSeparatorIsRefusedBeforeAnythingIsWritten() {
        val source = BufferFactory.managed().allocate(8.bytes)
        val dest = BufferFactory.managed().allocate(64.bytes)
        source.position(8)
        source.resetForRead()
        assertFailsWith<IllegalArgumentException> { source.encodeBase64Into(dest, lineLength = 5) }
        assertFailsWith<IllegalArgumentException> { source.encodeBase64Into(dest, lineLength = -4) }
        assertFailsWith<IllegalArgumentException> { source.encodeBase64Into(dest, lineLength = 4, lineSeparator = "") }
        assertFailsWith<IllegalArgumentException> { source.encodeBase64Into(dest, lineLength = 4, lineSeparator = "é") }
        assertEquals(0, dest.position())
    }

    @Test
    fun anOutputThatDoesNotFitWritesNothing() {
        val input = ByteArray(60) { it.toByte() }
        val source = BufferFactory.managed().allocate(60.bytes)
        for (b in input) source.writeByte(b)
        source.resetForRead()
        val need = base64EncodedLength(60, true, 16, 1)
        val dest = BufferFactory.managed().allocate((need - 1).bytes)
        for (i in 0 until need - 1) dest[i] = 0x55.toByte()
        assertFailsWith<BufferOverflowException> { source.encodeBase64Into(dest, lineLength = 16) }
        assertEquals(0, dest.position())
        assertEquals(0, source.position())
        for (i in 0 until need - 1) assertEquals(0x55, dest[i].toInt())
    }
}
