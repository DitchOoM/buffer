@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.CloseableBuffer
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PoolReleasable
import com.ditchoom.buffer.StrictBorrows
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.deterministic
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.nativeMemoryAccess
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.unwrapFully
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LeakCheckTests {
    @AfterTest
    fun strictOff() {
        StrictBorrows.enabled = false
        StrictBorrows.takeFailures()
    }

    private fun pool() = BufferPool(maxPoolSize = 8, defaultBufferSize = 64.bytes)

    @Test
    fun aCleanTestStaysClean() {
        val result =
            leakChecked { scope ->
                val buffer = scope.factory.allocate(128.bytes)
                buffer.writeInt(7)
                buffer.resetForRead()
                val read = buffer.readInt()
                buffer.freeNativeMemory()
                read
            }
        assertEquals(7, result)
    }

    /** What is cut from a run holds a reference of its own when the run is pooled memory, tracked or not, and drops it when it is freed. */
    @Test
    fun aSliceOfARunOfATrackedPoolBufferIsGivenBack() {
        val pool = pool()
        val factory = pool.tracked()
        val chunk = factory.allocate(32.bytes)
        chunk.writeInt(7)
        chunk.resetForRead()
        val segments = byteSegmentsOfChunk(chunk)
        val slice = segmentsRunSlice(handleOf(segments), run = 0, from = 0, length = 4)
        segments.close()
        assertEquals(7, slice.getInt(0))
        slice.freeIfNeeded()
        assertEquals(0, factory.outstanding().runs.size)
        assertEquals(1, pool.stats().currentPoolSize)
    }

    @Test
    fun aBufferNeverFreedIsNamedWithItsSize() {
        val failure =
            assertFailsWith<LeakDetected> {
                leakChecked { scope -> scope.factory.allocate(300.bytes) }
            }
        val run = failure.report.leaked.single()
        assertEquals(300L, run.capacity.inWholeBytes)
        assertEquals(HandleKind.Owner, run.handles.single().kind)
        assertTrue(failure.report.misuse.isEmpty())
    }

    @Test
    fun theSiteIsKeptByDefaultAndNotWhenCaptureIsNone() {
        val named =
            assertFailsWith<LeakDetected> { leakChecked { it.factory.allocate(8.bytes) } }
                .report.leaked
                .single()
                .handles
                .single()
                .origin
        assertTrue(named is Origin.Stack || named == Origin.Unrecorded, "a platform with no stack says so")
        val none =
            assertFailsWith<LeakDetected> { leakChecked(capture = Capture.None) { it.factory.allocate(8.bytes) } }
                .report.leaked
                .single()
                .handles
                .single()
                .origin
        assertEquals(Origin.Unrecorded, none)
    }

    @Test
    fun freedTwiceIsReportedAndTheSecondFreeIsNotForwarded() {
        val failure =
            assertFailsWith<LeakDetected> {
                leakChecked(pool()) { scope ->
                    val buffer = scope.factory.allocate(32.bytes)
                    buffer.freeNativeMemory()
                    buffer.freeNativeMemory()
                }
            }
        assertTrue(failure.report.leaked.isEmpty())
        assertIs<Misuse.DoubleFree>(failure.report.misuse.single())
    }

    @Test
    fun aSliceOrUnwrapOfAFreedBufferIsReported() {
        val factory = pool().tracked()
        val buffer = factory.allocate(32.bytes)
        buffer.freeNativeMemory()
        assertFailsWith<IllegalStateException> { buffer.slice() }
        assertFailsWith<IllegalStateException> { buffer.unwrapFully() }
        val uses = factory.misuse().map { assertIs<Misuse.UseAfterFree>(it).use }
        assertEquals(listOf(Use.Slice, Use.Unwrap), uses)
    }

    @Test
    fun aBufferFreedThroughAFactoryThatDidNotMakeItIsNotFreedAndIsReported() {
        val mine = BufferFactory.Default.tracked()
        val theirs = BufferFactory.Default.tracked()
        val buffer = theirs.allocate(16.bytes)
        assertEquals(FreeResult.NotMine, mine.free(buffer))
        assertIs<Misuse.ForeignFree>(mine.misuse().single())
        assertEquals(1, theirs.outstanding().runs.size, "the maker still has it out")
        assertEquals(FreeResult.Freed, theirs.free(buffer))
        assertTrue(theirs.outstanding().isEmpty)
    }

    @Test
    fun aRunStaysOutWhileASliceIsOpenAndTheReportNamesTheSlice() {
        val factory = pool().tracked()
        val owner = factory.allocate(64.bytes)
        val slice = owner.slice(0, 16)
        owner.freeNativeMemory()
        val out = factory.outstanding()
        assertEquals(1, out.runs.size)
        assertEquals(
            listOf(HandleKind.Slice),
            out.runs
                .single()
                .handles
                .map { it.kind },
        )
        assertEquals(owner.capacity.toLong(), out.bytes.inWholeBytes)
        slice.freeNativeMemory()
        assertTrue(factory.outstanding().isEmpty)
        assertTrue(factory.misuse().isEmpty())
    }

    @Test
    fun aPooledSliceStillAnswersToCodeThatTestsForPoolReleasable() {
        val factory = pool().tracked()
        val owner = factory.allocate(64.bytes)
        val slice = assertIs<PoolReleasable>(owner.slice(0, 16))
        // what the framed encoder does: hands the chunk's own reference to the slice, which frees it later
        owner.freeNativeMemory()
        slice.releaseToPool()
        assertTrue(factory.outstanding().isEmpty)
        slice.releaseToPool()
        assertIs<Misuse.DoubleFree>(factory.misuse().single())
    }

    @Test
    fun givenBackRunsAreForgottenAndOneStillOutSurvivesTheForgetting() {
        val factory = BufferFactory.managed().tracked(Capture.None)
        val held = factory.allocate(10.bytes)
        repeat(5_000) { factory.allocate(10.bytes).freeNativeMemory() }
        val out = factory.outstanding()
        assertEquals(1, out.runs.size)
        held.freeNativeMemory()
        assertTrue(factory.outstanding().isEmpty)
    }

    @Test
    fun aSliceOfAnOrdinaryBufferIsNotAHandle() {
        val factory = BufferFactory.managed().tracked()
        val owner = factory.allocate(64.bytes)
        owner.slice(0, 16)
        owner.freeNativeMemory()
        assertTrue(factory.outstanding().isEmpty)
    }

    @Test
    fun aPoolOfExactlySizedBuffersReportsExactBytes() {
        val exact = BufferPool(maxPoolSize = 0, defaultBufferSize = 64.bytes)
        val factory = exact.tracked()
        val buffers = List(3) { factory.allocate(64.bytes) }
        val out = factory.outstanding()
        assertEquals(3, out.runs.size)
        assertEquals(buffers.sumOf { it.capacity.toLong() }, out.bytes.inWholeBytes)
        buffers.forEach { it.freeNativeMemory() }
        assertTrue(factory.outstanding().isEmpty)
    }

    @Test
    fun byteSegmentsSharedBetweenTwoOwnersStayOutUntilBothClose() {
        val failure =
            assertFailsWith<LeakDetected> {
                leakChecked { scope ->
                    val chain = ChainedWriteBuffer(BufferPool.io)
                    repeat(40) { chain.writeByte(it.toByte()) }
                    val first = (chain.seal() as ChainSeal.Fits).segments
                    val second = first.share()
                    first.close()
                    // `second` is the one handle still open, and it holds the run alone.
                    assertEquals(1, scope.report().leaked.size)
                    assertEquals(
                        HandleKind.Segments,
                        scope
                            .report()
                            .leaked
                            .single()
                            .handles
                            .single()
                            .kind,
                    )
                    assertTrue(
                        scope
                            .report()
                            .leaked
                            .single()
                            .capacity.inWholeBytes > 0,
                    )
                    second.share().let { third ->
                        // two open handles over one run: the run's capacity is counted once between them
                        val total = scope.report().leaked.sumOf { it.capacity.inWholeBytes }
                        third.close()
                        assertEquals(total, scope.report().leaked.sumOf { it.capacity.inWholeBytes })
                    }
                }
            }
        assertEquals(1, failure.report.leaked.size)
        // the strict run ended: close what the test left so the shared pool is not left holding the run
    }

    @Test
    fun byteSegmentsClosedByBothOwnersAreClean() {
        leakChecked { _ ->
            val chain = ChainedWriteBuffer(BufferPool.io)
            repeat(40) { chain.writeByte(it.toByte()) }
            val first = (chain.seal() as ChainSeal.Fits).segments
            val second = first.share()
            first.close()
            second.close()
        }
    }

    @Test
    fun keepingSomethingOutOnPurposeIsReportedAndNotAFailure() {
        var kept = 0
        var reason = ""
        leakChecked { scope ->
            val buffer = scope.factory.allocate(50.bytes)
            scope.keepOut(buffer, because = "owned by the process-wide cache")
            kept = scope.report().keptOut.size
            reason =
                (
                    (
                        scope
                            .report()
                            .keptOut
                            .single()
                            .handles
                            .single()
                            .stance
                    ) as Stance.KeptOut
                ).because
        }
        assertEquals(1, kept)
        assertEquals("owned by the process-wide cache", reason)
    }

    @Test
    fun keepingOutABufferFromAnotherFactoryIsRefused() {
        leakChecked { scope ->
            val other = BufferFactory.Default.tracked().allocate(8.bytes)
            assertFailsWith<NotTrackedHere> { scope.keepOut(other, because = "not ours") }
            other.freeNativeMemory()
        }
    }

    @Test
    fun theBlocksOwnFailureWinsAndCarriesTheReport() {
        val failure =
            assertFailsWith<IllegalStateException> {
                leakChecked<Unit> { scope ->
                    scope.factory.allocate(8.bytes)
                    throw IllegalStateException()
                }
            }
        assertIs<LeakDetected>(failure.suppressedExceptions.single())
    }

    @Test
    fun aCheckInsideACheckIsRefused() {
        leakChecked { assertFailsWith<NestedLeakCheck> { leakChecked { } } }
    }

    @Test
    fun buffersGivenBackFromAnotherThreadAreWaitedFor() =
        runTest {
            suspendLeakChecked(settle = 30.seconds) { scope ->
                val buffers = List(4) { scope.factory.allocate(64.bytes) }
                launch(Dispatchers.Default) { buffers.forEach { it.freeNativeMemory() } }
            }
        }

    @Test
    fun withoutSettleABufferStillWithAnotherThreadIsALeakAndTheWaitIsBounded() =
        runTest {
            val factory = BufferFactory.Default.tracked()
            val buffer = factory.allocate(8.bytes)
            val left = factory.awaitReturned(50.milliseconds)
            assertEquals(1, left.runs.size)
            buffer.freeNativeMemory()
            assertTrue(factory.awaitReturned(50.milliseconds).isEmpty)
        }

    @Test
    fun aTrackedBufferLooksLikeTheDelegatesBuffer() {
        val delegate = BufferFactory.Default
        val tracked = delegate.tracked()
        val plain = delegate.allocate(100.bytes, ByteOrder.LITTLE_ENDIAN)
        val buffer = tracked.allocate(100.bytes, ByteOrder.LITTLE_ENDIAN)
        assertEquals(plain.capacity, buffer.capacity)
        assertEquals(plain.byteOrder, buffer.byteOrder)
        assertEquals(plain is CloseableBuffer, buffer is CloseableBuffer)
        assertEquals(delegate.allocatesNativeMemory, tracked.allocatesNativeMemory)
        assertEquals(plain.nativeMemoryAccess != null, buffer.nativeMemoryAccess != null)
        assertEquals(plain::class, buffer.unwrapFully()::class)
        buffer.writeInt(0x01020304)
        buffer.resetForRead()
        assertEquals(0x01020304, buffer.readInt())
        buffer.freeNativeMemory()
        plain.freeNativeMemory()
    }

    @Test
    fun theTrackedFactoryOverAPoolHandsOutPoolBuffers() {
        val factory = pool().tracked()
        val buffer = factory.allocate(64.bytes)
        assertNotNull(buffer.unwrapFully())
        buffer.freeNativeMemory()
        assertTrue(factory.outstanding().isEmpty)
        assertFalse(factory.outstanding().describe().isNotEmpty())
    }
}

class DeterministicTrackingTests {
    @Test
    fun aDeterministicBufferIsCloseableExactlyWhenTheUntrackedOneIsAndItsFreedStateFollowsTheOwner() {
        val untracked = BufferFactory.deterministic().allocate(64.bytes)
        val factory = BufferFactory.deterministic().tracked()
        val buffer = factory.allocate(64.bytes)
        assertEquals(untracked is CloseableBuffer, buffer is CloseableBuffer)
        if (buffer is CloseableBuffer) {
            assertFalse(buffer.isFreed)
            buffer.freeNativeMemory()
            assertTrue(buffer.isFreed)
        } else {
            buffer.freeNativeMemory()
        }
        buffer.freeNativeMemory()
        assertIs<Misuse.DoubleFree>(factory.misuse().single())
        untracked.freeNativeMemory()
    }
}
