package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.releaseSegmentsRun
import com.ditchoom.buffer.pool.segmentsRunSlice
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.test.Test

/**
 * Model checks the one place a stream processor's segments meet a second thread: the processor passes the runs of a
 * value (`releaseSegmentsRun`, the last one closing the handle) while a consumer on another thread frees a slice it was
 * handed of run 0 (twice, as a careless caller might). Whatever the interleaving, each of the two links goes back to its
 * owner exactly once, run 0's only after both the stream passed it and its slice was freed, and no handle stays open.
 *
 * The stream side is one thread (a processor is single-threaded), so the passing steps are one actor sequence's
 * operations in program order; the slice is made before the threads start.
 */
@OptIn(InternalBufferApi::class)
class SegmentRunsLincheckTest {
    private val baseline = openSegmentCount()
    private val released = AtomicIntegerArray(2)
    private val runs: List<ReadBuffer> =
        List(2) {
            val buffer = BufferFactory.managed().allocate(4.bytes)
            repeat(4) { i -> buffer.writeByte(i.toByte()) }
            buffer.resetForRead()
            buffer
        }
    private val segments: ByteSegments = foreignByteSegments(runs) { released.incrementAndGet(runs.indexOfFirst { r -> r === it }) }
    private val handle = handleOf(segments.giveAway())
    private val slice = segmentsRunSlice(handle, 0, 1, 2)

    @Volatile private var passed = 0

    @Operation
    fun passNextRun() {
        if (passed < 2) releaseSegmentsRun(handle, passed++)
    }

    @Operation
    fun freeSlice() = slice.freeNativeMemory()

    @Validate
    fun eachLinkWentBackExactlyOnce() {
        while (passed < 2) releaseSegmentsRun(handle, passed++)
        slice.freeNativeMemory()
        check(released.get(0) == 1 && released.get(1) == 1) { "releases ${released.get(0)}, ${released.get(1)}" }
        check(openSegmentCount() == baseline) { "open handles ${openSegmentCount()}, were $baseline" }
    }

    @Test
    fun aSliceFreedWhileTheStreamPassesItsRun() {
        ModelCheckingOptions()
            .threads(2)
            .iterations(1)
            .invocationsPerIteration(3_000)
            .addGuarantee(forClasses("com.ditchoom.buffer.pool.FreeList").allMethods().treatAsAtomic())
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::passNextRun)
                        actor(::passNextRun)
                    }
                    thread {
                        actor(::freeSlice)
                        actor(::freeSlice)
                    }
                }
            }.check(this::class)
    }
}
