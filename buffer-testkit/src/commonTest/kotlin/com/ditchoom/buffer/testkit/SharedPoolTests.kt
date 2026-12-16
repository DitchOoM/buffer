@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class SharedPoolTests {
    @Test
    fun aRunTakenAndGivenBackLeavesTheSharedPoolWhereItWas() {
        sharedPoolChecked {
            val run = BufferPool.io.acquire(1000.bytes)
            BufferPool.io.release(run)
        }
    }

    @Test
    fun idleRunsAreNotALeak() {
        val warm = List(5) { BufferPool.io.acquire(100.bytes) }
        warm.forEach { BufferPool.io.release(it) }
        sharedPoolChecked {
            val again = BufferPool.io.acquire(100.bytes)
            BufferPool.io.release(again)
        }
    }

    @Test
    fun aRunNotGivenBackIsNamedBySizeClass() {
        val taken = ArrayList<com.ditchoom.buffer.ReadWriteBuffer>()
        try {
            val failure = assertFailsWith<SharedPoolLeak> { sharedPoolChecked { taken += BufferPool.io.acquire(4000.bytes) } }
            assertEquals(1, failure.grown.sumOf { it.out })
            assertTrue(
                failure.grown
                    .single()
                    .runSize.inWholeBytes >= 4000,
            )
        } finally {
            taken.forEach { BufferPool.io.release(it) }
        }
        sharedPoolChecked { }
    }

    @Test
    fun theSuspendFormWorksInsideRunTest() =
        runTest {
            suspendSharedPoolChecked {
                val run = BufferPool.io.acquire(2000.bytes)
                BufferPool.io.release(run)
            }
        }
}
