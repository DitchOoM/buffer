@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.retainedBytesOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A queue of held encoded messages (an MQTT retransmit queue) costs about the payload, not a pool run per message:
 * [retainedBytesOf] counts the memory the handles keep alive.
 */
class RetainedMemoryTest {
    private class Payload(
        private val size: Int,
    ) : Codec<Unit> {
        override val wireSize: WireSize = WireSize.exact(size.bytes)

        override fun wireSize(
            value: Unit,
            context: EncodeContext,
        ): WireSize = wireSize

        override fun encode(
            buffer: WriteBuffer,
            value: Unit,
            context: EncodeContext,
        ) {
            for (i in 0 until size) buffer.writeByte((i % 127).toByte())
        }

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ) = Unit
    }

    /** The bytes `messages` held values keep alive, each made by [make] and all held at once. */
    private fun held(
        size: Int,
        messages: Int,
        make: (Payload) -> Encoded,
    ): Long {
        val payload = Payload(size)
        val queue = ArrayList<Encoded>(messages)
        var total = 0L
        try {
            repeat(messages) {
                val encoded = make(payload)
                assertEquals(size.toLong(), encoded.size.inWholeBytes)
                total += encoded.held().retainedBytesOf()
                queue += encoded
            }
        } finally {
            queue.forEach { it.close() }
        }
        return total
    }

    private fun viaSegments(payload: Payload): Encoded = Encoded.issue(payload.encodeToSegments(Unit))

    private fun viaOwned(payload: Payload): Encoded = payload.encodeOwned(Unit)

    @Test
    fun aQueueOfHeldSmallMessagesCostsAtMostFourTimesItsPayload() {
        val messages = 10_000
        val threshold = HELD_COMPACT_BELOW.inWholeBytes.toInt()
        for (size in intArrayOf(64, 512, 4096)) {
            if (size > threshold) continue
            val segments = held(size, messages / 20, ::viaSegments) * 20 // 64 KiB a message: 10,000 would be 640 MB native
            val owned = held(size, messages, ::viaOwned)
            val payload = messages.toLong() * size
            println("retained $messages x $size B: encodeToSegments $segments B, encodeOwned $owned B (payload $payload B)")
            assertTrue(owned <= 4 * payload, "$size B owned messages hold $owned B for $payload B of payload")
            assertTrue(segments >= payload, "encodeToSegments sends at once and keeps its runs: $segments B")
        }
    }

    @Test
    fun aValueAboveTheThresholdKeepsItsRunsAndOneRunIsBounded() {
        val size = HELD_COMPACT_BELOW.inWholeBytes.toInt() + 1
        val total = held(size, messages = 100, ::viaOwned)
        println("retained 100 x $size B above the threshold: $total B")
        assertEquals(0L, total % 100, "every message holds the same bytes")
        assertTrue(total / 100 >= size)
    }

    /** What each way of holding costs per message, for the PERFORMANCE.md table: printed, and ordered by an assertion. */
    @Test
    fun theWaysOfHoldingAMessageCostWhatTheTableSays() {
        val smallLinks = BufferPool(ThreadingMode.MultiThreaded, defaultBufferSize = 8.KiB)
        for (size in intArrayOf(64, 512, 4096, 16384)) {
            val perMessage = LinkedHashMap<String, Long>()
            for (
            (name, pool, below) in
            listOf(
                Triple("8 KiB links (the former EncodeLinks)", smallLinks, ByteCount.ZERO),
                Triple("io runs, no compaction", BufferPool.io, ByteCount.ZERO),
                Triple("io runs, compact below 4 KiB", BufferPool.io, 4.KiB),
                Triple("io runs, compact below 16 KiB", BufferPool.io, 16.KiB),
                Triple("io runs, compact below 32 KiB", BufferPool.io, 32.KiB),
            )
            ) {
                val chain = ChainedWriteBuffer(pool, compactBelow = below)
                val queue = ArrayList<ByteSegments>()
                repeat(200) {
                    repeat(size) { i -> chain.writeByte((i % 127).toByte()) }
                    queue += byteSegmentsOf(chain.sealHandle())
                }
                perMessage[name] = queue.sumOf { it.retainedBytesOf() } / queue.size
                queue.forEach { it.close() }
            }
            println("held bytes per message at $size B: $perMessage")
            assertTrue(perMessage.getValue("io runs, no compaction") >= 16.KiB.inWholeBytes, "a run is whole: $perMessage")
            val smallest = listOf(256, 1024, 4096, 16384).first { it >= size }.toLong()
            assertEquals(smallest, perMessage.getValue("io runs, compact below 32 KiB"))
        }
    }
}
