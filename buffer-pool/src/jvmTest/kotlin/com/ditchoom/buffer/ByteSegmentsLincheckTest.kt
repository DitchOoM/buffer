package com.ditchoom.buffer

import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ForeignRelease
import com.ditchoom.buffer.pool.RunKind
import com.ditchoom.buffer.pool.SegmentTable
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.openSegmentCount
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

private const val FREE_LIST = "com.ditchoom.buffer.pool.FreeList"

/** One value of [length] bytes whose single run counts its own release. */
@OptIn(InternalBufferApi::class)
private fun counted(
    length: Int,
    releases: AtomicInteger,
): ByteSegments {
    val buffer = BufferFactory.managed().allocate(length.bytes)
    repeat(length) { buffer.writeByte(it.toByte()) }
    buffer.resetForRead()
    val handle = SegmentTable.begin()
    val slot = SegmentTable.slotOf(handle)
    slot.run(slot.link(buffer, RunKind.Foreign(ForeignRelease { releases.incrementAndGet() })), 0, length)
    return byteSegmentsOf(handle)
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
@OptIn(InternalBufferApi::class)
class ByteSegmentsSlotLincheckTest {
    private val baseline = openSegmentCount()
    private val releases = AtomicInteger()
    private val made = AtomicInteger(1)
    private val a = counted(5, releases)
    private val extra = ConcurrentLinkedQueue<ByteSegments>()

    @Volatile private var moved: ByteSegments? = null

    @Volatile private var other: ByteSegments? = null

    private fun sizeOf(segments: ByteSegments?): String =
        if (segments == null) {
            "none"
        } else {
            try {
                segments.size.inWholeBytes.toString()
            } catch (gone: SegmentsGone) {
                "gone"
            }
        }

    @Operation
    fun closeA() = a.close()

    @Operation
    fun sizeA(): String = sizeOf(a)

    @Operation
    fun giveAwayA(): String =
        try {
            moved = a.giveAway()
            "moved"
        } catch (gone: SegmentsGone) {
            "gone"
        }

    @Operation
    fun sizeMoved(): String = sizeOf(moved)

    @Operation
    fun closeMoved() {
        moved?.close()
    }

    private fun open(n: Int) {
        made.incrementAndGet()
        other = counted(n, releases).also { extra.add(it) }
    }

    @Operation
    fun openTwo() = open(2)

    @Operation
    fun openThree() = open(3)

    @Operation
    fun sizeOther(): String = sizeOf(other)

    @Validate
    fun everyValueReleasedItsMemoryExactlyOnce() {
        a.close()
        moved?.close()
        extra.forEach { it.close() }
        check(releases.get() == made.get()) { "${made.get()} values made, ${releases.get()} releases" }
        check(openSegmentCount() == baseline) { "open handles ${openSegmentCount()}, were $baseline" }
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
@OptIn(InternalBufferApi::class)
class ByteSegmentsShareLincheckTest {
    private val baseline = openSegmentCount()
    private val releases = AtomicInteger()
    private val a = counted(6, releases)
    private val b = a.share()

    @Volatile private var c: ByteSegments? = null

    private fun read(segments: ByteSegments?): String =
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

    @Validate
    fun theRunWentBackOnceAfterTheLastClose() {
        check(releases.get() <= 1) { "released ${releases.get()} times" }
        a.close()
        b.close()
        c?.close()
        check(releases.get() == 1) { "released ${releases.get()} times after every handle closed" }
        check(openSegmentCount() == baseline) { "open handles ${openSegmentCount()}, were $baseline" }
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
