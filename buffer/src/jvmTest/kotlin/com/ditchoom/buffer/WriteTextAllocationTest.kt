package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * `writeText` allocates nothing in steady state, on heap and default buffers, in every script. The
 * heap path used to wrap the text in a `CharBuffer` (56 B) on every call.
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
            "managed" to { n -> BufferFactory.managed().allocate(n) },
            "default" to { n -> BufferFactory.Default.allocate(n) },
            // Not `deterministic`: below JDK 21 without --add-opens its direct buffer has no native
            // address, and that fallback still goes through a CharsetEncoder (jvmFfmTest covers the
            // FFM deterministic buffer, which encodes straight to its address).
        )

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
                    val bytes = steadyStateBytes(text, allocate, policy, case)
                    if (bytes != 0L) failures += "$bytes B/call [$case]"
                }
            }
        }
        assertEquals(emptyList(), failures, "writeText allocated")
    }

    /** Checks the bytes once, warms up, then measures one write's allocation. */
    private fun steadyStateBytes(
        text: String,
        allocate: (Int) -> PlatformBuffer,
        policy: TextPolicy<*, *>,
        label: String,
    ): Long {
        val expected = text.encodeToByteArray()
        val buffer = allocate(expected.size)
        val write = {
            buffer.position(0)
            buffer.writeText(text, policy)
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
            val buffer = BufferFactory.managed().allocate(expected.size)
            buffer.writeText(text, Utf8.Lenient)
            assertEquals(expected.size, buffer.position(), "length for ${text.length} chars")
            buffer.resetForRead()
            assertContentEquals(expected, buffer.readByteArray(expected.size), "bytes for ${text.length} chars")
        }
    }
}
