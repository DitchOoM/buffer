package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Counts memory accesses, not time: the shared word-wise cores (`bulkIndexOf`, `bulkMismatch`, `bulkCompareEquals`,
 * `fnv1aHashRange`, `bulkXorMask`) must touch a 4 KiB range with at most 4096 / 8 + 16 reads, whatever machine runs them. A core that
 * fell back to one read a byte would take 4096 and fail on every platform, in microseconds. What a core is handed (a `getLong`) is a
 * counting memory; what each memory kind and platform path does with it is the dispatch's business, see BulkProbe in
 * buffer-pool for the measured table.
 */
class BulkAccessCountTest {
    private val n = 4096
    private val budget = n / Long.SIZE_BYTES + 16

    private class Memory(
        val bytes: ByteArray,
    ) {
        var accesses = 0

        fun long(at: Int): Long {
            accesses++
            var v = 0L
            for (i in 0 until Long.SIZE_BYTES) v = v or ((bytes[at + i].toLong() and 0xFF) shl (8 * i))
            return v
        }

        fun byte(at: Int): Byte {
            accesses++
            return bytes[at]
        }
    }

    private fun zeros() = Memory(ByteArray(n) { 1 })

    @Test
    fun indexOfByteScansWords() {
        val m = zeros()
        assertEquals(-1, bulkIndexOf(0, n, 9, m::long, m::byte))
        assertTrue(m.accesses <= budget, "indexOf read ${m.accesses} times for $n bytes, budget $budget")
    }

    @Test
    fun indexOfByteFindsInTheLastWordWithinBudget() {
        val m = zeros()
        m.bytes[n - 3] = 9
        assertEquals(n - 3, bulkIndexOf(0, n, 9, m::long, m::byte))
        assertTrue(m.accesses <= budget, "indexOf read ${m.accesses} times, budget $budget")
    }

    @Test
    fun mismatchComparesWords() {
        val a = zeros()
        val b = zeros()
        assertEquals(
            -1,
            bulkMismatch(0, 0, n, n, n, a::long, b::long, a::byte, b::byte),
        )
        assertTrue(a.accesses + b.accesses <= 2 * budget, "mismatch read ${a.accesses + b.accesses} times, budget ${2 * budget}")
    }

    @Test
    fun contentEqualsComparesWords() {
        val a = zeros()
        val b = zeros()
        assertTrue(bulkCompareEquals(0, 0, n, a::long, b::long, a::byte, b::byte))
        assertTrue(a.accesses + b.accesses <= 2 * budget, "equals read ${a.accesses + b.accesses} times, budget ${2 * budget}")
    }

    @Test
    fun hashMixesWords() {
        val m = zeros()
        fnv1aHashRange(FNV64_OFFSET_BASIS, 0, n, m::long, m::byte)
        assertTrue(m.accesses <= budget, "hash read ${m.accesses} times, budget $budget")
    }

    @Test
    fun xorMaskWorksInWords() {
        val m = zeros()
        var writes = 0
        bulkXorMask(
            pos = 0,
            size = n,
            maskLong = 0x0102030401020304L,
            mask = 0x01020304,
            maskOffset = 0,
            getLong = m::long,
            setLong = { _, _ -> writes++ },
            getByte = m::byte,
            setByte = { _, _ -> writes++ },
        )
        assertTrue(m.accesses + writes <= 2 * budget, "xorMask touched ${m.accesses + writes} times, budget ${2 * budget}")
    }

    @Test
    fun theCounterSeesAByteLoop() {
        // The negative control: the one-byte-a-turn scan this test exists to refuse costs one access a byte, over any budget.
        val m = zeros()
        var found = -1
        for (i in 0 until n) {
            if (m.byte(i) == 9.toByte()) {
                found = i
                break
            }
        }
        assertEquals(-1, found)
        assertEquals(n, m.accesses)
        assertTrue(m.accesses > budget)
    }
}
