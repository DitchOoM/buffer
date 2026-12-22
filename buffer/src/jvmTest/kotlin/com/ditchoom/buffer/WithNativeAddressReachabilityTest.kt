package com.ditchoom.buffer

import java.lang.ref.WeakReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.startCoroutine
import kotlin.coroutines.suspendCoroutine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The address `withNativeAddress` hands out stays valid until its block ends, also for a buffer that nothing else refers to. */
class WithNativeAddressReachabilityTest {
    private lateinit var buffer: WeakReference<PlatformBuffer>
    private lateinit var suspended: Continuation<Unit>
    private val ended = ArrayList<Int>()

    @Test
    fun theBufferIsKeptWhileTheBlockIsSuspended() {
        val sending: suspend () -> Int = {
            unreferenced().withNativeAddress { _, length ->
                suspendCoroutine { suspended = it }
                length
            }
        }
        sending.startCoroutine(Continuation(EmptyCoroutineContext) { ended += it.getOrThrow() })

        // Once a buffer that was dropped later is collected, so is every other that nothing refers to.
        val dropped = WeakReference(BufferFactory.Default.allocate(SIZE.bytes))
        while (dropped.get() != null) System.gc()

        assertNotNull(buffer.get(), "the buffer was collected while a block still had its address")
        suspended.resume(Unit)
        assertEquals(listOf(SIZE), ended)
    }

    private fun unreferenced(): PlatformBuffer = BufferFactory.Default.allocate(SIZE.bytes).also { buffer = WeakReference(it) }

    private companion object {
        const val SIZE = 64
    }
}
