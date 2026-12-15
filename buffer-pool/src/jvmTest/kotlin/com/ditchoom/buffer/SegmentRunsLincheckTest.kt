package com.ditchoom.buffer

import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegTable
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
class SegmentRunsLincheckTest {
    // Its own table: a model checker rewinds the plain fields it saw written between runs but not the atomics, so a
    // table that outlived one run would hand the next a link another run still holds.
    private val table =
        object : SegTable() {
            override fun stripeHint(): Int = 0
        }
    private val released = AtomicIntegerArray(2)
    private val runs: List<ReadBuffer> =
        List(2) {
            val buffer = BufferFactory.managed().allocate(4.bytes)
            repeat(4) { i -> buffer.writeByte(i.toByte()) }
            buffer.resetForRead()
            buffer
        }
    private val handle: Long =
        table.begin().also { made ->
            val slot = table.slotOf(made)
            val kind = RunKind.Foreign(ForeignRelease { released.incrementAndGet(runs.indexOfFirst { r -> r === it }) })
            for (buffer in runs) slot.run(slot.link(buffer, kind), buffer.position(), buffer.limit())
        }
    private val slice = table.retainedSlice(handle, 0, 1, 2)

    @Volatile private var passed = 0

    @Operation
    fun passNextRun() {
        if (passed < 2) table.releasePassed(handle, passed++)
    }

    @Operation
    fun freeSlice() = slice.freeIfNeeded()

    private fun opened(length: Int): Long {
        val buffer = BufferFactory.managed().allocate(length.bytes)
        repeat(length) { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        return table.begin().also {
            val slot = table.slotOf(it)
            slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { })), 0, length)
        }
    }

    @Validate
    fun eachLinkWentBackExactlyOnce() {
        while (passed < 2) table.releasePassed(handle, passed++)
        slice.freeIfNeeded()
        check(released.get(0) == 1 && released.get(1) == 1) { "releases ${released.get(0)}, ${released.get(1)}" }
        check(table.openCount() == 0) { "open handles ${table.openCount()}" }
        // The links that went back (to the slot that passed them or to the stack) serve the next values, each its own.
        val again = List(3) { n -> opened(n + 1) }
        again.forEachIndexed { n, h ->
            check(table.sizeOf(h) == n + 1) { "value $n reads ${table.sizeOf(h)} bytes" }
            table.close(h)
        }
        check(table.openCount() == 0) { "open handles ${table.openCount()} after reuse" }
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
