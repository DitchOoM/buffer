package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegTable
import com.ditchoom.buffer.pool.SegmentsGone
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

private const val FREE_LIST = "com.ditchoom.buffer.pool.FreeList"

/**
 * A handle of [table], the way [com.ditchoom.buffer.pool.ByteSegments] uses the process-wide one. Each test instance makes
 * its own [SegTable]: a model checker rewinds the plain fields it saw written between runs but not the atomics, so a table
 * that outlived one run (its stack heads moved on, its slots' spare links rewound) would hand the next run a link that is
 * still held.
 */
private class Handle(
    val table: SegTable,
    val raw: Long,
) {
    val size: Int get() = table.sizeOf(raw)

    fun close() = table.close(raw)

    fun giveAway() = Handle(table, table.giveAway(raw))

    fun share() = Handle(table, table.share(raw))

    inline fun forEachRun(block: (ReadBuffer) -> Unit) {
        val runs = table.runCount(raw)
        for (i in 0 until runs) block(table.runView(raw, i))
    }
}

/** A table whose threads all share one stripe: a replayed interleaving meets the same cell, and threads contend for it. */
private fun oneStripeTable(): SegTable =
    object : SegTable() {
        override fun stripeHint(): Int = 0
    }

/** One value of [length] bytes whose single run counts its own release. */
private fun counted(
    table: SegTable,
    length: Int,
    releases: AtomicInteger,
): Handle {
    val buffer = BufferFactory.managed().allocate(length.bytes)
    repeat(length) { buffer.writeByte(it.toByte()) }
    buffer.resetForRead()
    val handle = table.begin()
    val slot = table.slotOf(handle)
    slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { releases.incrementAndGet() })), 0, length)
    return Handle(table, handle)
}

/**
 * Model checks the handle slots: close, give-away and use of a stale handle, with a new owner taking the slot a close freed.
 *
 * Thread 1 holds the first handle `a` and works through close, a repeated (stale) close, give-away and size. Thread 2 opens
 * values that reuse the freed slot. Whatever the interleaving: a stale handle reads as gone and never as a new owner's
 * bytes, a stale close never ends a new owner's value, a give-away moves the runs rather than copying or releasing them,
 * and every value releases its memory exactly once.
 *
 * The follow-ups of a give-away and of an open (`moved`, `other`) are touched by one thread only, so the model's
 * sequential specification can replay them; the free lists are atomic here, their own CAS loops are not under test.
 */
class ByteSegmentsSlotLincheckTest {
    private val table = oneStripeTable()
    private val releases = AtomicInteger()
    private val made = AtomicInteger(1)
    private val a = counted(table, 5, releases)
    private val extra = ConcurrentLinkedQueue<Handle>()

    @Volatile private var moved: Handle? = null

    @Volatile private var other: Handle? = null

    // The second thread's own value, so each follow-up is touched by one thread only.
    @Volatile private var otherB: Handle? = null

    private fun sizeOf(segments: Handle?): String =
        if (segments == null) {
            "none"
        } else {
            try {
                segments.size.toString()
            } catch (gone: SegmentsGone) {
                "gone"
            }
        }

    @Operation
    fun closeA() = a.close()

    @Operation
    fun sizeA(): String = sizeOf(a)

    @Operation(nonParallelGroup = "moved")
    fun giveAwayA(): String =
        try {
            moved = a.giveAway()
            "moved"
        } catch (gone: SegmentsGone) {
            "gone"
        }

    @Operation(nonParallelGroup = "moved")
    fun sizeMoved(): String = sizeOf(moved)

    @Operation(nonParallelGroup = "moved")
    fun closeMoved() {
        moved?.close()
    }

    private fun readOf(segments: Handle?): String =
        if (segments == null) {
            "none"
        } else {
            try {
                var sum = 0
                var runs = 0
                segments.forEachRun {
                    runs++
                    while (it.hasRemaining()) sum += it.readByte()
                }
                "read $runs runs sum $sum"
            } catch (gone: SegmentsGone) {
                "gone"
            }
        }

    private fun open(n: Int) {
        made.incrementAndGet()
        other = counted(table, n, releases).also { extra.add(it) }
    }

    @Operation(nonParallelGroup = "other")
    fun closeOther() {
        other?.close()
    }

    @Operation(nonParallelGroup = "otherB")
    fun openThreeB() {
        made.incrementAndGet()
        otherB = counted(table, 3, releases).also { extra.add(it) }
    }

    @Operation(nonParallelGroup = "otherB")
    fun readOtherB(): String = readOf(otherB)

    @Operation(nonParallelGroup = "otherB")
    fun closeOtherB() {
        otherB?.close()
    }

    @Operation(nonParallelGroup = "other")
    fun openTwo() = open(2)

    @Operation(nonParallelGroup = "other")
    fun openThree() = open(3)

    @Operation(nonParallelGroup = "other")
    fun sizeOther(): String = sizeOf(other)

    /** The bytes `other` reads, summed: a link or slot that was reused wrongly shows another value's bytes. */
    @Operation(nonParallelGroup = "other")
    fun readOther(): String = readOf(other)

    @Validate
    fun everyValueReleasedItsMemoryExactlyOnce() {
        a.close()
        moved?.close()
        extra.forEach { it.close() }
        check(releases.get() == made.get()) { "${made.get()} values made, ${releases.get()} releases" }
        check(table.openCount() == 0) { "open handles ${table.openCount()}" }
    }

    private fun slotOptions() =
        ModelCheckingOptions()
            .threads(2)
            .iterations(1)
            .invocationsPerIteration(3_000)
            .addGuarantee(forClasses(FREE_LIST).allMethods().treatAsAtomic())

    @Test
    fun aStaleCloseNeverEndsTheValueThatReusedTheSlot() {
        slotOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::closeA)
                        actor(::closeA)
                        actor(::sizeA)
                    }
                    thread {
                        actor(::openTwo)
                        actor(::sizeOther)
                        actor(::openThree)
                        actor(::sizeOther)
                    }
                }
            }.check(this::class)
    }

    /** The slot and the link a close freed go to the next open: that value reads its own bytes, not the closed one's. */
    @Test
    fun aSlotAndLinkReusedAfterACloseReadTheirOwnBytes() {
        slotOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::closeA)
                        actor(::openThreeB)
                        actor(::readOtherB)
                        actor(::closeOtherB)
                        actor(::openThreeB)
                        actor(::readOtherB)
                    }
                    thread {
                        actor(::openTwo)
                        actor(::readOther)
                        actor(::closeOther)
                        actor(::openThree)
                        actor(::readOther)
                    }
                }
            }.check(this::class)
    }

    @Test
    fun aGiveAwayRacingAClose() {
        slotOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::giveAwayA)
                        actor(::sizeMoved)
                        actor(::closeMoved)
                        actor(::sizeA)
                    }
                    thread {
                        actor(::closeA)
                        actor(::openTwo)
                        actor(::sizeOther)
                        actor(::sizeA)
                    }
                }
            }.check(this::class)
    }

    @Test
    fun twoGiveAwaysOfOneHandleMoveItOnce() {
        slotOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::giveAwayA)
                        actor(::sizeA)
                    }
                    thread {
                        actor(::giveAwayA)
                        actor(::sizeA)
                    }
                }
            }.check(this::class)
    }
}

/**
 * Model checks run references with `share()`: one value held by `a` (thread 1) and its share `b` (thread 2), `a` sharing
 * again as `c`. Whatever the order of reads, shares and closes, the run goes back exactly once, only after the last of the
 * handles closed, and a handle's reads never see a closed one's state.
 */
class ByteSegmentsShareLincheckTest {
    private val table = oneStripeTable()
    private val releases = AtomicInteger()
    private val a = counted(table, 6, releases)
    private val b = a.share()

    @Volatile private var c: Handle? = null

    // Opened by the second thread after its close: it takes the slot (and the link) that close freed.
    @Volatile private var fresh: Handle? = null
    private val freshReleases = AtomicInteger()

    private fun read(segments: Handle?): String =
        if (segments == null) {
            "none"
        } else {
            try {
                var sum = 0
                segments.forEachRun { sum += it.remaining() }
                "read $sum"
            } catch (gone: SegmentsGone) {
                "gone"
            }
        }

    @Operation
    fun readA(): String = read(a)

    @Operation
    fun readB(): String = read(b)

    @Operation
    fun readC(): String = read(c)

    @Operation
    fun shareA(): String =
        try {
            c = a.share()
            "shared"
        } catch (gone: SegmentsGone) {
            "gone"
        }

    @Operation
    fun closeA() = a.close()

    @Operation
    fun closeB() = b.close()

    @Operation
    fun closeC() {
        c?.close()
    }

    @Operation
    fun releasedSoFar(): Int = releases.get()

    @Operation(nonParallelGroup = "fresh")
    fun openFresh() {
        fresh = counted(table, 4, freshReleases)
    }

    @Operation(nonParallelGroup = "fresh")
    fun readFresh(): String = read(fresh)

    @Operation(nonParallelGroup = "fresh")
    fun closeFresh() {
        fresh?.close()
    }

    @Validate
    fun theRunWentBackOnceAfterTheLastClose() {
        check(releases.get() <= 1) { "released ${releases.get()} times" }
        a.close()
        b.close()
        c?.close()
        fresh?.close()
        check(releases.get() == 1) { "released ${releases.get()} times after every handle closed" }
        check(freshReleases.get() == if (fresh == null) 0 else 1) { "the fresh value released ${freshReleases.get()} times" }
        check(table.openCount() == 0) { "open handles ${table.openCount()}" }
    }

    private fun shareOptions() =
        ModelCheckingOptions()
            .threads(2)
            .iterations(1)
            .invocationsPerIteration(4_000)
            .addGuarantee(forClasses(FREE_LIST).allMethods().treatAsAtomic())

    @Test
    fun sharingReadingAndClosingFromTwoOwners() {
        shareOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::shareA)
                        actor(::readC)
                        actor(::closeA)
                        actor(::readA)
                        actor(::closeC)
                    }
                    thread {
                        actor(::readB)
                        actor(::releasedSoFar)
                        actor(::closeB)
                        actor(::readB)
                    }
                }
            }.check(this::class)
    }

    /** The last close frees the slot and its link; the value opened next reuses both and reads only its own bytes. */
    @Test
    fun aValueOpenedAfterTheLastCloseReusesTheSlotAndLink() {
        shareOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::closeA)
                        actor(::readA)
                    }
                    thread {
                        actor(::closeB)
                        actor(::openFresh)
                        actor(::readFresh)
                        actor(::closeFresh)
                        actor(::readFresh)
                    }
                }
            }.check(this::class)
    }

    @Test
    fun theTwoLastClosesRaceForTheRelease() {
        shareOptions()
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::closeA)
                        actor(::readA)
                    }
                    thread {
                        actor(::closeB)
                        actor(::readB)
                    }
                }
            }.check(this::class)
    }
}
