package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** `writeNulTerminated` writes the UTF-8 bytes of the text and one zero byte, atomically, on every factory. */
class NulTerminatedTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private val high = Char(0xD83D).toString()
    private val texts = listOf("", "a", "hello", "é", "中文", "😀 emoji", "x".repeat(300), "mixed é中😀 text")

    private fun expected(text: String): ByteArray = text.encodeToByteArray() + byteArrayOf(0)

    @Test
    fun writesTheBytesAndTheTerminator() {
        for ((name, factory) in factories) {
            for (text in texts) {
                val size = text.nulTerminatedSize()
                assertEquals(expected(text).size, size, "$name: size of '$text'")
                val buffer = factory.allocate((size + 7).bytes)
                try {
                    buffer.position(3)
                    val result = buffer.writeNulTerminated(text)
                    assertEquals(true, result === buffer, "$name: chains")
                    assertEquals(3 + size, buffer.position(), "$name: position advanced by the bytes including NUL")
                    val want = expected(text)
                    for (i in want.indices) assertEquals(want[i], buffer[3 + i], "$name: '$text' byte $i")
                } finally {
                    buffer.freeNativeMemory()
                }
            }
        }
    }

    @Test
    fun anExactFitSucceedsAndOneByteShortWritesNothing() {
        for ((name, factory) in factories) {
            val text = "short é中"
            val size = text.nulTerminatedSize()
            val exact = factory.allocate(size.bytes)
            val tight = factory.allocate((size - 1).bytes)
            try {
                exact.writeNulTerminated(text)
                assertEquals(size, exact.position(), "$name: exact fit")
                for (i in 0 until size - 1) tight[i] = 0x55.toByte()
                assertFailsWith<BufferOverflowException>("$name: one byte short") { tight.writeNulTerminated(text) }
                assertEquals(0, tight.position(), "$name: position unchanged")
                for (i in 0 until size - 1) assertEquals(0x55, tight[i].toInt(), "$name: byte $i untouched")
            } finally {
                exact.freeNativeMemory()
                tight.freeNativeMemory()
            }
        }
    }

    @Test
    fun anEmbeddedNulIsRefusedAndNothingIsWritten() {
        for ((name, factory) in factories) {
            val buffer = factory.allocate(32.bytes)
            try {
                assertFailsWith<IllegalArgumentException>("$name: NUL in text") { buffer.writeNulTerminated("ab\u0000cd") }
                assertEquals(0, buffer.position(), "$name: position unchanged")
            } finally {
                buffer.freeNativeMemory()
            }
        }
    }

    @Test
    fun aStrictPolicyRefusesAnUnpairedSurrogateAtomically() {
        for ((name, factory) in factories) {
            val buffer = factory.allocate(32.bytes)
            try {
                assertFailsWith<MalformedTextException>("$name: strict") { buffer.writeNulTerminated("a${high}b", Utf8.Strict) }
                assertEquals(0, buffer.position(), "$name: position unchanged")
                buffer.writeNulTerminated("a${high}b", Utf8.Lenient)
                assertEquals("a�b".encodeToByteArray().size + 1, buffer.position(), "$name: lenient substitutes")
            } finally {
                buffer.freeNativeMemory()
            }
        }
    }
}
