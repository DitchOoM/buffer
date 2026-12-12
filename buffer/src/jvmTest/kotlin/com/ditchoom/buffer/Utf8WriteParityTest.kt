package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.nio.charset.MalformedInputException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Every UTF-8 write path on the JVM (heap, native, and a direct buffer with no resolvable address)
 * writes the reference bytes: the JDK's for well-formed text, U+FFFD per unpaired surrogate for
 * [Utf8.Lenient]. `writeString` and [Utf8.Strict] refuse an unpaired surrogate wherever it sits, and a
 * refused or overflowing write leaves the position where it was. The cases put every sequence length,
 * and a lone surrogate, at the start, middle and end, and on both sides of the 512-char window edge and
 * of an ASCII run.
 */
class Utf8WriteParityTest {
    private class AddresslessDirectBuffer(
        byteBuffer: ByteBuffer,
    ) : BaseJvmBuffer(byteBuffer) {
        override fun slice(byteOrder: ByteOrder): PlatformBuffer = AddresslessDirectBuffer(byteBuffer.slice())

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer = AddresslessDirectBuffer(byteBuffer.sliceRange(offset, length))
    }

    private val kinds =
        listOf<Pair<String, (Int) -> PlatformBuffer>>(
            "managed" to { n -> BufferFactory.managed().allocate(n.bytes) },
            "default" to { n -> BufferFactory.Default.allocate(n.bytes) },
            "addressless direct" to { n -> AddresslessDirectBuffer(ByteBuffer.allocateDirect(n)) },
        )

    // Built from char codes, so no compiler can rewrite an unpaired literal.
    private val high = Char(0xD83D).toString()
    private val low = Char(0xDE00).toString()

    private val pieces = listOf("a", "\u007F", "\u0080", "é", "ÿ", "߿", "ࠀ", "中", "￿", "😀", high, low)

    private val texts: List<String> =
        buildList {
            add("")
            for (p in pieces) {
                add(p)
                add(p + "abc")
                add("abc" + p)
                add("abc" + p + "abc")
                add(p + p)
            }
            add(high + low) // a pair
            add(low + high) // two lone halves
            add("ab" + high + high + low + "cd")
            add("ascii only, a long enough run to unroll: " + "x".repeat(70))
            add("x".repeat(40) + "é" + "y".repeat(40) + "😀" + "z".repeat(40))
            add("Größe café façade naïve résumé")
            add("传感器/七号楼/三层/十二号房间/温度")
            for (n in listOf(510, 511, 512, 513, 1023, 1024, 1025)) {
                for (p in pieces) add("a".repeat(n - 1) + p + "x")
                add("a".repeat(n - 1) + "😀") // the pair's high half on the window edge
                add("中".repeat(n - 1) + "😀" + "a")
            }
        }

    private fun reference(text: String): ByteArray = Utf8TextEncoder.encodeSubstituting(text)

    private fun wellFormed(text: String): Boolean = Utf8TextEncoder.firstMalformedIndex(text) < 0

    private fun describe(text: String): String {
        val codes = text.takeLast(SHOWN_CHARS).map { it.code.toString(16) }
        return if (text.length <= SHOWN_CHARS) "$codes" else "${text.length} chars ending $codes"
    }

    @Test
    fun everyPathWritesTheReferenceBytes() {
        for (text in texts) {
            val expected = reference(text)
            if (wellFormed(text)) {
                assertContentEquals(text.encodeToByteArray(), expected, "reference = JDK for ${describe(text)}")
            }
            for ((kind, allocate) in kinds) {
                val writes =
                    buildList<Pair<String, PlatformBuffer.() -> Unit>> {
                        add("Lenient" to { writeText(text, Utf8.Lenient) })
                        if (wellFormed(text)) {
                            add("Strict" to { writeText(text, Utf8.Strict) })
                            add("writeString" to { writeString(text) })
                        }
                    }
                for ((name, writeOnce) in writes) {
                    val label = "$kind/$name ${describe(text)}"
                    val buffer = allocate(expected.size + 2)
                    buffer.writeByte(7)
                    buffer.writeOnce()
                    assertEquals(1 + expected.size, buffer.position(), "length $label")
                    buffer.resetForRead()
                    buffer.readByte()
                    assertContentEquals(expected, buffer.readByteArray(expected.size), "bytes $label")
                }
            }
        }
    }

    @Test
    fun anUnpairedSurrogateIsRefusedWhereverItIs() {
        for (text in texts.filterNot(::wellFormed)) {
            for ((kind, allocate) in kinds) {
                val label = "$kind ${describe(text)}"
                val buffer = allocate(reference(text).size + 2)
                buffer.writeByte(7)
                assertFailsWith<MalformedInputException>(label) { buffer.writeString(text) }
                assertEquals(1, buffer.position(), "a refused writeString moved the position: $label")
                assertFailsWith<MalformedTextException.UnpairedSurrogate>(label) { buffer.writeText(text, Utf8.Strict) }
                assertEquals(1, buffer.position(), "a refused Strict write moved the position: $label")
            }
        }
    }

    @Test
    fun oneByteShortOverflowsAndLeavesThePosition() {
        for (text in texts.filter { it.isNotEmpty() }) {
            val size = reference(text).size
            for ((kind, allocate) in kinds) {
                val label = "$kind ${describe(text)}"
                val buffer = allocate(size + 1)
                buffer.writeByte(7)
                buffer.setLimit(size) // one byte short
                assertFailsWith<BufferOverflowException>("Lenient $label") { buffer.writeText(text, Utf8.Lenient) }
                assertEquals(1, buffer.position(), "Lenient $label")
                if (wellFormed(text)) {
                    assertFailsWith<BufferOverflowException>("writeString $label") {
                        buffer.writeString(text)
                    }
                    assertEquals(1, buffer.position(), "writeString $label")
                }
            }
        }
    }

    private companion object {
        const val SHOWN_CHARS = 8
    }
}
