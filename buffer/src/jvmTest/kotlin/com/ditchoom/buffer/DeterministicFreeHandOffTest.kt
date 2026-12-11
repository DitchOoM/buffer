package com.ditchoom.buffer

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The free-then-use contract across threads: a free that happens-before a use makes the use throw
 * [IllegalStateException], even though the freed state is a plain (non-volatile) field read on every
 * data operation.
 *
 * The interleaving is forced, not raced: the reader runs its read hot (so the JIT has compiled it),
 * parks on a latch, the freeing thread frees and then releases the latch, and only then does the
 * reader read again. The latch is the happens-before edge the contract requires.
 */
class DeterministicFreeHandOffTest {
    private fun assertUseAfterHandedOffFreeThrows(
        owner: PlatformBuffer,
        view: ReadBuffer,
    ) {
        val parked = CountDownLatch(1)
        val freed = CountDownLatch(1)
        var hotSum = 0L
        var afterFree: Throwable? = null
        val reader =
            thread(name = "reader") {
                // Hot before the free: the same reads, compiled, are what must see it afterwards.
                repeat(200_000) {
                    view.position(0)
                    hotSum += view.readInt()
                }
                parked.countDown()
                freed.await()
                view.position(0)
                afterFree = runCatching { view.readInt() }.exceptionOrNull()
            }
        assertTrue(parked.await(30, TimeUnit.SECONDS), "reader never got hot")
        val freer = thread(name = "freer") { owner.freeNativeMemory() }
        freer.join()
        freed.countDown()
        reader.join(TimeUnit.SECONDS.toMillis(30))
        assertEquals(0x11223344L * 200_000, hotSum)
        assertFailsWith<IllegalStateException> { afterFree?.let { throw it } }
    }

    private fun filledDeterministic(): PlatformBuffer {
        val buffer = BufferFactory.deterministic().allocate(64.bytes)
        repeat(16) { buffer.writeInt(0x11223344) }
        buffer.resetForRead()
        return buffer
    }

    @Test
    fun `a free handed off to another thread makes its reads throw`() {
        val buffer = filledDeterministic()
        assertUseAfterHandedOffFreeThrows(buffer, buffer)
    }

    @Test
    fun `a free handed off to another thread makes reads of a slice throw`() {
        val buffer = filledDeterministic()
        buffer.position(4)
        assertUseAfterHandedOffFreeThrows(buffer, buffer.slice())
    }

    @Test
    fun `a free handed off to another thread makes reads of a slice of a slice throw`() {
        val buffer = filledDeterministic()
        buffer.position(4)
        val slice = buffer.slice()
        slice.position(4)
        assertUseAfterHandedOffFreeThrows(buffer, slice.slice())
    }
}
