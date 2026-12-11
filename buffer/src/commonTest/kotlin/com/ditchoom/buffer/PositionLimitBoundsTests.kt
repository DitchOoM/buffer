package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.withBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A seek or a limit change past the end throws [BufferOverflowException] and a negative one throws
 * [IllegalArgumentException], on every platform, and either leaves the cursor untouched. JVM used to
 * leak java.nio's `IllegalArgumentException` for both, Apple threw `IllegalArgumentException` for
 * both, and JS/WASM/Linux accepted the value and failed on a later access instead.
 */
class PositionLimitBoundsTests {
    private val factories =
        listOf(
            "Default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "shared" to BufferFactory.shared(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private fun forEachBuffer(block: (String, ReadWriteBuffer) -> Unit) {
        for ((name, factory) in factories) {
            val parent = factory.allocate(CAPACITY.bytes)
            try {
                block(name, parent)
                parent.resetForWrite()
                val slice = parent.slice()
                block("$name slice", slice)
            } finally {
                parent.freeNativeMemory()
            }
        }
        val pool = BufferPool(defaultBufferSize = CAPACITY.bytes)
        try {
            pool.withBuffer(CAPACITY.bytes) { pooled -> block("pooled", pooled) }
        } finally {
            pool.clear()
        }
    }

    @Test
    fun seekPastTheLimitThrowsOverflowAndKeepsThePosition() =
        forEachBuffer { name, buffer ->
            buffer.setLimit(4)
            buffer.position(2)
            assertFailsWith<BufferOverflowException>("$name: position(limit + 1)") { buffer.position(5) }
            assertFailsWith<BufferOverflowException>("$name: position(MAX_VALUE)") { buffer.position(Int.MAX_VALUE) }
            assertEquals(2, buffer.position(), "$name: position unchanged")
            buffer.position(4)
            assertEquals(4, buffer.position(), "$name: seeking to the limit itself is allowed")
        }

    @Test
    fun negativeSeekThrowsIllegalArgumentAndKeepsThePosition() =
        forEachBuffer { name, buffer ->
            buffer.position(1)
            assertFailsWith<IllegalArgumentException>("$name: position(-1)") { buffer.position(-1) }
            assertFailsWith<IllegalArgumentException>("$name: position(MIN_VALUE)") { buffer.position(Int.MIN_VALUE) }
            assertEquals(1, buffer.position(), "$name: position unchanged")
        }

    @Test
    fun limitPastTheCapacityThrowsOverflowAndKeepsTheLimit() =
        forEachBuffer { name, buffer ->
            val capacity = buffer.limit()
            buffer.setLimit(capacity - 1)
            assertFailsWith<BufferOverflowException>("$name: setLimit(capacity + 1)") { buffer.setLimit(capacity + 1) }
            assertFailsWith<BufferOverflowException>("$name: setLimit(MAX_VALUE)") { buffer.setLimit(Int.MAX_VALUE) }
            assertEquals(capacity - 1, buffer.limit(), "$name: limit unchanged")
            buffer.setLimit(capacity)
            assertEquals(capacity, buffer.limit(), "$name: a limit equal to the capacity is allowed")
        }

    @Test
    fun negativeLimitThrowsIllegalArgumentAndKeepsTheLimit() =
        forEachBuffer { name, buffer ->
            val limit = buffer.limit()
            assertFailsWith<IllegalArgumentException>("$name: setLimit(-1)") { buffer.setLimit(-1) }
            assertFailsWith<IllegalArgumentException>("$name: setLimit(MIN_VALUE)") { buffer.setLimit(Int.MIN_VALUE) }
            assertEquals(limit, buffer.limit(), "$name: limit unchanged")
        }

    private companion object {
        const val CAPACITY = 16
    }
}
