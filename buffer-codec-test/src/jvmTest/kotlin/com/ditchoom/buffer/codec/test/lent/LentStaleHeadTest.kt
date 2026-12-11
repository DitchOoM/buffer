package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PublishHead
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketType
import com.ditchoom.buffer.codec.test.lent.mqtt.PublishProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.bufferOf
import com.ditchoom.buffer.codec.test.lent.mqtt.publishBytes
import com.ditchoom.buffer.codec.wire.WireDecodeException
import com.ditchoom.buffer.codec.wire.WireFailure
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.fail

/**
 * A lent head stamps its chunk's generation and checks it on every read of the chunk, so a head kept
 * past its chunk's recycling fails as [WireFailure.StaleHead] instead of reading the next frame's bytes.
 */
class LentStaleHeadTest {
    private fun frame(topic: String): ByteArray =
        publishBytes(Delivery.atLeastOnce(PacketId.of(7)), Retain.NotRetained, topic, PublishProperties.None, ByteArray(8) { it.toByte() })

    private fun head(input: ReadBuffer): Mqtt5PublishHead {
        val frame = Mqtt5Frames.peek(input, 1 shl 20).fold({ it }, { fail("not ready") })
        return Mqtt5Publish.head(input, frame)
    }

    private fun assertStale(read: () -> Unit) {
        val e = assertFailsWith<WireDecodeException> { read() }
        val stale = assertIs<WireFailure.StaleHead>(e.failure)
        assertEquals(PacketType.Publish, stale.message)
        assertNotEquals(stale.stamped, stale.current)
    }

    @Test
    fun aHeadKeptPastItsChunksRecyclingFailsAsStale() {
        val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = 256.bytes)
        val first = pool.acquire(256.bytes) as PlatformBuffer
        first.writeBytes(frame("kept/topic"))
        first.resetForRead()
        val kept = head(first)
        kept.withTopic(first) { assertEquals(10, it.remaining()) }
        first.freeNativeMemory()

        val next = pool.acquire(256.bytes) as PlatformBuffer
        next.writeBytes(frame("next/topic/longer"))
        next.resetForRead()
        assertStale { kept.withTopic(next) { fail("lent another frame's topic") } }
        assertStale { kept.topic(next) }
        assertStale { kept.properties(next) }
        assertStale { kept.topicAlias(next) }
        assertStale { kept.payloadOffset(next) }
        assertStale { kept.payloadLength(next) }
        assertStale { kept.withPayload(next) { fail("lent another frame's payload") } }

        // The chunk's own head still reads.
        val fresh = head(next)
        assertEquals("next/topic/longer", fresh.topic(next))
        next.freeNativeMemory()
    }

    @Test
    fun aHeadFromAPooledChunkIsStaleAgainstAnotherBuffer() {
        val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = 256.bytes)
        val chunk = pool.acquire(256.bytes) as PlatformBuffer
        chunk.writeBytes(frame("a/b"))
        chunk.resetForRead()
        val pooled = head(chunk)
        assertStale { pooled.topic(bufferOf(frame("a/b"))) }
        chunk.freeNativeMemory()
    }

    @Test
    fun aSliceReadsWithItsChunksHead() {
        val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = 256.bytes)
        val chunk = pool.acquire(256.bytes) as PlatformBuffer
        chunk.writeBytes(frame("s/t"))
        chunk.resetForRead()
        val slice = chunk.slice() as PlatformBuffer
        val h = head(slice)
        assertEquals("s/t", h.topic(chunk))
        assertEquals("s/t", h.topic(slice))
        slice.freeNativeMemory()
        chunk.freeNativeMemory()
    }
}
