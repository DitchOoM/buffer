package com.ditchoom.buffer

import com.ditchoom.buffer.MalformedTextException
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * `writeText` and `writeText(UTF-8)` allocate nothing in steady state, on heap, default and
 * address-less direct buffers, in every script. Every path but the native one used to wrap the text
 * in a `CharBuffer` (56 B) on every call.
 */
class WriteTextAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private val texts =
        listOf(
            "ascii" to "sensors/building-7/floor-3/room-12/temperature",
            "latin1" to "Größe café façade naïve résumé",
            "cjk3" to "传感器/七号楼/三层/十二号房间/温度",
            "emoji4" to "😀🎉👍🚀",
        )

    private val kinds =
        listOf<Pair<String, (Int) -> PlatformBuffer>>(
            "managed" to { n -> BufferFactory.managed().allocate(n.bytes) },
            "default" to { n -> BufferFactory.Default.allocate(n.bytes) },
            // What Android's direct buffers, JDK 17-20 without --add-opens, and a fat jar without
            // `Multi-Release` get: a direct buffer whose address this library cannot resolve.
            "addressless direct" to { n -> AddresslessDirectBuffer(ByteBuffer.allocateDirect(n)) },
        )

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

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private fun bytesPerCall(block: () -> Unit): Long {
        val calls = 2_000
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            for (i in 0 until calls) block()
            val after = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            best = minOf(best, (after - before) / calls)
        }
        return best
    }

    @Test
    fun writeTextAllocatesNothing() {
        val failures = mutableListOf<String>()
        val texts = texts.flatMap { (script, unit) -> listOf(1, 12, 400).map { "$script x$it" to unit.repeat(it) } }
        for ((label, text) in texts) {
            for ((kind, allocate) in kinds) {
                for (policy in listOf(Utf8.Strict, Utf8.Lenient)) {
                    val case = "$label/$kind/${policy::class.simpleName}"
                    val bytes = steadyStateBytes(text, allocate, case) { writeText(text, policy) }
                    if (bytes != 0L) failures += "$bytes B/call [$case]"
                }
                val case = "$label/$kind/writeText"
                val bytes = steadyStateBytes(text, allocate, case) { writeText(text) }
                if (bytes != 0L) failures += "$bytes B/call [$case]"
            }
        }
        assertEquals(emptyList(), failures, "a UTF-8 write allocated")
    }

    /** Checks the bytes once, warms up, then measures one write's allocation. */
    private fun steadyStateBytes(
        text: String,
        allocate: (Int) -> PlatformBuffer,
        label: String,
        writeOnce: PlatformBuffer.() -> Unit,
    ): Long {
        val expected = text.encodeToByteArray()
        val buffer = allocate(expected.size)
        val write = {
            buffer.position(0)
            buffer.writeOnce()
        }
        write()
        buffer.resetForRead()
        assertContentEquals(expected, buffer.readByteArray(expected.size), label)
        buffer.resetForWrite()
        repeat(20_000) { write() } // warm up to the compiled steady state
        return bytesPerCall { write() }
    }

    @Test
    fun lenientHeapWriteMatchesTheJdkAcrossWindowEdges() {
        // Lone surrogates become U+FFFD, a pair split across the 512-char window still encodes as
        // one scalar, and every length around the 32-char in-place limit agrees with the JDK.
        val pieces = listOf("a", "é", "中", "😀", "\uD800", "\uDC00")
        val cases =
            buildList {
                for (n in listOf(31, 32, 33, 511, 512, 513, 1025)) {
                    for (p in pieces) add("中".repeat(n - 1) + p + "x")
                    add("中".repeat(n - 1) + "😀") // the pair's high half lands on the edge
                }
                add("\uD800")
                add("x\uDBFF")
                add("\uDC00\uD800")
            }
        for (text in cases) {
            // The JDK's own encoder substitutes '?' for a lone surrogate; Lenient's bytes are U+FFFD.
            val expected = Utf8TextEncoder.encodeSubstituting(text)
            val buffer = BufferFactory.managed().allocate(expected.size.bytes)
            buffer.writeText(text, Utf8.Lenient)
            assertEquals(expected.size, buffer.position(), "length for ${text.length} chars")
            buffer.resetForRead()
            assertContentEquals(expected, buffer.readByteArray(expected.size), "bytes for ${text.length} chars")
        }
    }

    @Test
    fun addresslessDirectWritesTheSameBytesAsTheHeap() {
        // Lone surrogates anywhere (last included: Android's encoder once dropped a trailing one's
        // U+FFFD), pairs, every UTF-8 length; Lenient substitutes, Strict refuses
        // without moving the position.
        val cases = listOf("a", "é", "中", "😀", "\uD800", "x\uDBFF", "\uDC00\uD800", "a\uD800b", "😀é中a")
        for (text in cases) {
            val expected = Utf8TextEncoder.encodeSubstituting(text)
            val lenient = AddresslessDirectBuffer(ByteBuffer.allocateDirect(expected.size + 2))
            lenient.writeByte(7)
            lenient.writeText(text, Utf8.Lenient)
            assertEquals(1 + expected.size, lenient.position(), "lenient length of ${text.map { it.code }}")
            lenient.resetForRead()
            lenient.readByte()
            val codes = text.map { it.code }
            assertContentEquals(expected, lenient.readByteArray(expected.size), "lenient bytes of $codes")

            val strict = AddresslessDirectBuffer(ByteBuffer.allocateDirect(expected.size + 2))
            strict.writeByte(7)
            if (Utf8TextEncoder.firstMalformedIndex(text) >= 0) {
                assertFailsWith<MalformedTextException.UnpairedSurrogate> { strict.writeText(text, Utf8.Strict) }
                assertEquals(1, strict.position(), "a refused write moved the position")
            } else {
                strict.writeText(text, Utf8.Strict)
                strict.resetForRead()
                strict.readByte()
                assertContentEquals(expected, strict.readByteArray(expected.size), "strict bytes of $codes")
            }
        }
    }

    @Test
    fun addresslessDirectOverflowThrowsBeforeWritingPastTheLimit() {
        val buffer = AddresslessDirectBuffer(ByteBuffer.allocateDirect(4))
        buffer.writeByte(7)
        assertFailsWith<BufferOverflowException> { buffer.writeText("abcd") }
        assertFailsWith<BufferOverflowException> { buffer.writeText("ab中", Utf8.Lenient) }
        assertEquals(1, buffer.position())
    }

    /** A wrapper that implements nothing of the text machinery: every byte goes through the buffer it wraps. */
    private class PlainWrapper(
        private val inner: PlatformBuffer,
    ) : WriteBuffer by inner

    @Test
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    fun aPlainWrapperWritesTextWithoutAllocating() {
        val failures = mutableListOf<String>()
        val texts = texts.flatMap { (script, unit) -> listOf(1, 12, 400).map { "$script x$it" to unit.repeat(it) } }
        for ((label, text) in texts) {
            for ((kind, allocate) in kinds) {
                val expected = text.encodeToByteArray()
                val inner = allocate(expected.size)
                val wrapper = PlainWrapper(inner)
                for (case in listOf("writeText", "Strict", "Lenient")) {
                    val write = {
                        inner.position(0)
                        when (case) {
                            "writeText" -> wrapper.writeText(text)
                            "Strict" -> wrapper.writeText(text, Utf8.Strict)
                            else -> wrapper.writeText(text, Utf8.Lenient)
                        }
                    }
                    val _ = write()
                    inner.resetForRead()
                    assertContentEquals(expected, inner.readByteArray(expected.size), "$label/$kind/$case")
                    inner.resetForWrite()
                    repeat(20_000) { val _ = write() }
                    val bytes = bytesPerCall { val _ = write() }
                    if (bytes != 0L) failures += "$bytes B/call [$label/$kind/$case through a plain wrapper]"
                }
            }
        }
        assertEquals(emptyList(), failures, "a plain wrapper's text write allocated")
    }
}
