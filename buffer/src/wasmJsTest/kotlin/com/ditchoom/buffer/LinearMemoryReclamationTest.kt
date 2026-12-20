// Sizes and offsets here are deliberately literal: each test picks its own byte count so the
// exact-fit free list keeps them independent of execution order, and naming those would obscure
// the one property that matters about them — that they differ. Matches the convention in
// ReadStringDirectUtf8Test and WriteStringLoneSurrogateTest.
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.withPooling
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Mechanism-level regression gate for wasmJs linear-memory reclamation, read straight off the
 * allocator's own counters rather than inferred from an OutOfMemoryError.
 *
 * These assertions used to run the other way round: they pinned the broken behaviour, where
 * [LinearMemoryAllocator] was a pure bump allocator with no deallocation entry point and
 * [LinearBuffer] inherited the empty `freeNativeMemory` default, so releasing a buffer reclaimed
 * nothing and `deterministic().use { }` leaked. They now assert that releasing a buffer gives its
 * block back.
 *
 * Every test uses its own [SIZE_CLASS] value. Reuse is exact-fit, and wasm tests share one process
 * with one global allocator, so distinct sizes keep the tests independent of execution order.
 *
 * `@Suppress("TooManyFunctions")`: one test per reclamation path, so the count is set by the number
 * of paths rather than by anything extractable.
 */
@Suppress("TooManyFunctions")
class LinearMemoryReclamationTest {
    private fun watermark(): Int = LinearMemoryAllocator.getAllocationStats().totalAllocated

    private fun freeListBytes(): Int = LinearMemoryAllocator.getAllocationStats().freeListBytes

    private fun reusedBlocks(): Int = LinearMemoryAllocator.getAllocationStats().reusedBlocks

    @Test
    fun allocationAdvancesTheWatermark() {
        val size = sizeClass(0)
        val before = watermark()
        BufferFactory.Default.allocate(size.bytes)
        assertTrue(watermark() >= before + size, "expected the bump pointer to advance by at least $size")
    }

    /**
     * The core defect, inverted. `freeNativeMemory()` is the documented way to hand native memory
     * back; on a LinearBuffer it used to change nothing.
     */
    @Test
    fun freeNativeMemoryReclaimsTheBlock() {
        val before = watermark()
        val buffer = BufferFactory.Default.allocate(sizeClass(1).bytes)
        assertTrue(watermark() > before, "allocation should have consumed linear memory")
        buffer.freeNativeMemory()
        assertEquals(before, watermark(), "freeNativeMemory() must return the block to the allocator")
    }

    /** Same for the scope-exit form, which is what `use { }` calls underneath. */
    @Test
    fun deterministicUseBlockReclaimsImmediately() {
        val before = watermark()
        BufferFactory.deterministic().allocate(sizeClass(2).bytes).use { it.writeByte(1) }
        assertEquals(
            before,
            watermark(),
            "deterministic().use { } is documented to free immediately, with no GC involved",
        )
    }

    /** An allocate/use/release loop must reach a flat steady state, not a rising watermark. */
    @Test
    fun repeatedAllocateAndReleaseDoesNotGrowTheWatermark() {
        val size = sizeClass(3)
        BufferFactory.Default.allocate(size.bytes).use { it.writeByte(1) }
        val afterFirst = watermark()
        repeat(ITERATIONS) { BufferFactory.Default.allocate(size.bytes).use { buffer -> buffer.writeByte(1) } }
        assertEquals(afterFirst, watermark(), "$ITERATIONS allocate/release cycles must not accumulate")
    }

    /**
     * A block freed from the middle of the heap (not the top, so the bump pointer cannot simply
     * rewind) is parked on the size-classed free list and handed back out to the next request of the
     * same size — exactly once.
     */
    @Test
    fun freedBlockIsHandedBackOutExactlyOnce() {
        val size = sizeClass(4)
        val first = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        val pinnedAbove = BufferFactory.Default.allocate(size.bytes) as LinearBuffer

        val reusedBefore = reusedBlocks()
        first.freeNativeMemory()
        assertTrue(freeListBytes() > 0, "a non-top-of-heap block should be parked on the free list")

        val recycled = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        assertEquals(first.baseOffset, recycled.baseOffset, "the freed block should satisfy the next request")
        assertEquals(reusedBefore + 1, reusedBlocks(), "reuse should be counted")

        // The block must not still be on the free list after being handed out.
        val fresh = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        assertNotEquals(first.baseOffset, fresh.baseOffset, "a freed block must not be issued twice")
        assertNotEquals(pinnedAbove.baseOffset, fresh.baseOffset, "a live block must not be reissued")
    }

    /** Releasing twice must reclaim once — a double free would corrupt the free list. */
    @Test
    fun doubleFreeReclaimsOnce() {
        val size = sizeClass(5)
        val buffer = BufferFactory.Default.allocate(size.bytes)
        BufferFactory.Default.allocate(size.bytes) // pins `buffer` below the top of the heap

        buffer.freeNativeMemory()
        val afterFirstFree = freeListBytes()
        buffer.freeNativeMemory()
        assertEquals(afterFirstFree, freeListBytes(), "the second release must be a no-op")

        val recycled = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        val fresh = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        assertNotEquals(recycled.baseOffset, fresh.baseOffset, "the block must not be on the free list twice")
    }

    @Test
    fun isFreedTracksTheRelease() {
        val buffer = BufferFactory.Default.allocate(sizeClass(6).bytes)
        val closeable = buffer as CloseableBuffer
        assertFalse(closeable.isFreed, "a fresh buffer is not freed")
        buffer.freeNativeMemory()
        assertTrue(closeable.isFreed, "isFreed must reflect the release")
    }

    // ============================================================================
    // Slice lifetime — slices alias the parent's memory and must never free it
    // ============================================================================

    /**
     * The main hazard the free list introduces. A slice shares the parent's `baseOffset`; if it were
     * treated as an owner, releasing it would hand a live block back to the allocator, which would
     * then reissue memory the parent is still writing to.
     */
    @Test
    fun releasingASliceDoesNotReclaimTheParentBlock() {
        val size = sizeClass(7)
        val parent = BufferFactory.Default.allocate(size.bytes)
        val afterAllocate = watermark()
        val freeListBefore = freeListBytes()

        val slice = parent.slice()
        slice.freeNativeMemory()

        assertEquals(afterAllocate, watermark(), "a slice must not return its parent's block")
        assertEquals(freeListBefore, freeListBytes(), "a slice must not reach the free list")
        assertFalse((slice as CloseableBuffer).isFreed, "a non-owning view is never 'freed'")

        // The parent is still usable, and still the owner.
        parent.writeByte(7)
        parent.freeNativeMemory()
        assertEquals(afterAllocate - alignUp(size), watermark(), "the parent still owns the block")
    }

    /** A slice stays a valid view of the parent for as long as the parent is alive. */
    @Test
    fun sliceReadsThroughToTheParentWhileTheParentIsAlive() {
        val parent = BufferFactory.Default.allocate(sizeClass(8).bytes)
        parent.writeInt(0x0BADF00D)
        parent.resetForRead()

        val slice = parent.slice()
        slice.use { assertEquals(0x0BADF00D, it.readInt()) }

        parent.position(0)
        assertEquals(0x0BADF00D, parent.readInt(), "using the slice must not disturb the parent")
        parent.freeNativeMemory()
    }

    /**
     * `wrapNativeAddress` hands back a view of memory the caller owns. Releasing it must not push
     * somebody else's address onto the free list.
     */
    @Test
    fun wrappedExternalAddressIsNeverReclaimed() {
        val size = sizeClass(9)
        val owner = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        val afterAllocate = watermark()
        val freeListBefore = freeListBytes()

        val wrapped = PlatformBuffer.wrapNativeAddress(owner.nativeAddress, size)
        wrapped.freeNativeMemory()

        assertEquals(afterAllocate, watermark(), "wrapping must not take ownership")
        assertEquals(freeListBefore, freeListBytes(), "an externally-owned address must not be parked")
        owner.freeNativeMemory()
    }

    /**
     * Blocks at or above the free list's array-backed size classes take the map-backed path. Same
     * contract, different bookkeeping, so it gets its own round trip.
     */
    @Test
    fun largeBlocksAreReclaimedAndReused() {
        val size = LARGE_SIZE
        val first = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        BufferFactory.Default.allocate(size.bytes) // pins `first` below the top of the heap

        first.freeNativeMemory()
        val recycled = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        assertEquals(first.baseOffset, recycled.baseOffset, "a large freed block should be reused")

        val fresh = BufferFactory.Default.allocate(size.bytes) as LinearBuffer
        assertNotEquals(first.baseOffset, fresh.baseOffset, "a large block must not be issued twice")
    }

    // ============================================================================
    // Allocator boundaries
    // ============================================================================

    /** The escape hatch: a managed buffer never touches linear memory, so the watermark is untouched. */
    @Test
    fun managedFactoryDoesNotConsumeLinearMemory() {
        val before = watermark()
        repeat(REPEATS) { BufferFactory.managed().allocate(sizeClass(10).bytes).writeByte(1) }
        assertEquals(before, watermark(), "managed() must not draw from linear memory")
    }

    /**
     * WASM has no GC-backed alternative for linear memory, so `deterministic()` draws from the same
     * allocator as `Default` and costs the same. What it documents — release is immediate and does
     * not wait on a collector — is now true of both.
     */
    @Test
    fun deterministicMatchesDefaultAndBothAreCloseable() {
        val size = sizeClass(11)
        val before = watermark()
        val deterministic = BufferFactory.deterministic().allocate(size.bytes)
        val deterministicCost = watermark() - before

        val beforeDefault = watermark()
        val default = BufferFactory.Default.allocate(size.bytes)
        val defaultCost = watermark() - beforeDefault

        assertEquals(defaultCost, deterministicCost, "deterministic() draws from the same allocator as Default")
        assertTrue(deterministic is CloseableBuffer && default is CloseableBuffer)
        default.freeNativeMemory()
        deterministic.freeNativeMemory()
        assertEquals(before, watermark(), "both must reclaim on release")
    }

    /** Reuse via a pool: the pool holds one buffer and hands it back out without new linear memory. */
    @Test
    fun poolingReusesInsteadOfReclaiming() {
        val size = sizeClass(12)
        val pool =
            com.ditchoom.buffer.pool
                .BufferPool(defaultBufferSize = size.bytes)
        val factory = BufferFactory.Default.withPooling(pool)
        repeat(WARMUP) { factory.allocate(size.bytes).also { it.writeByte(1) }.freeNativeMemory() }
        val afterWarm = watermark()
        repeat(REPEATS) { factory.allocate(size.bytes).also { it.writeByte(1) }.freeNativeMemory() }
        assertEquals(
            afterWarm,
            watermark(),
            "a warmed pool must satisfy further requests without new linear memory",
        )
    }

    /**
     * `toReadBuffer` allocates before it writes, and the write can still fail: [Utf8.Strict] on
     * ill-formed text under the default [SizeHint.UpperBound], or a [SizeHint.BytesPerChar] guess
     * too small for the corpus. Dropping the buffer there is invisible on a GC-managed backend, so
     * this is the one platform where the leak is observable — and where it matters, since linear
     * memory is never returned to the engine and the pool is capped.
     *
     * Read off the watermark rather than inferred from an eventual OOM, so a regression names
     * itself instead of surfacing as an unrelated allocation failure much later.
     */
    @Test
    fun toReadBufferReclaimsItsAllocationWhenTheStrictWriteRejects() {
        val before = watermark()
        assertFailsWith<MalformedTextException.UnpairedSurrogate> {
            (("" + Char(0xD83D)) + "tail").toReadBuffer(Utf8.Strict, SizeHint.UpperBound, BufferFactory.Default)
        }
        assertEquals(
            before,
            watermark(),
            "a rejected strict write must hand its allocation back, not strand it in the pool",
        )
    }

    @Test
    fun toReadBufferReclaimsItsAllocationWhenTheGuessOverflows() {
        val before = watermark()
        assertFailsWith<BufferOverflowException> {
            "€€€€€€€€".toReadBuffer(Utf8.Lenient, SizeHint.BytesPerChar(1f), BufferFactory.Default)
        }
        assertEquals(before, watermark(), "an overflowing sizing guess must not strand its allocation")
    }

    /** The success path still owns its bytes — the release above must not be eager. */
    @Test
    fun toReadBufferKeepsItsAllocationOnSuccess() {
        val before = watermark()
        val readBuffer = "€ ok".toReadBuffer(Utf8.Strict, SizeHint.UpperBound, BufferFactory.Default)
        assertTrue(watermark() > before, "the returned buffer must still hold live linear memory")
        assertEquals("€ ok", readBuffer.readText(readBuffer.remaining(), Utf8.Strict))
    }

    private fun alignUp(size: Int): Int = (size + ALIGN - 1) and (ALIGN - 1).inv()

    /** A distinct exact-fit size class per test, so tests cannot recycle each other's blocks. */
    private fun sizeClass(index: Int): Int = BASE_SIZE + index * ALIGN

    private companion object {
        private const val BASE_SIZE = 4096
        private const val ALIGN = 8

        /** Above the free list's array-backed size classes, so it exercises the map-backed path. */
        private const val LARGE_SIZE = 128 * 1024
        private const val ITERATIONS = 1000
        private const val REPEATS = 64
        private const val WARMUP = 8
    }
}
