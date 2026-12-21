package com.ditchoom.buffer

import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import java.nio.Buffer
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFails
import kotlin.test.assertTrue

/** How a range copy claims and frees a base's duplicate: the real one, or a deliberately broken one the model must reject. */
internal interface RangeProtocol {
    fun <R> run(
        base: BaseJvmBuffer,
        block: (ByteBuffer) -> R,
    ): R
}

/** The production code: [BaseJvmBuffer.withRangeDuplicate], claim by atomic exchange, release by release store. */
internal object RealRangeProtocol : RangeProtocol {
    override fun <R> run(
        base: BaseJvmBuffer,
        block: (ByteBuffer) -> R,
    ): R = base.withRangeDuplicate { block(it) }
}

/** Control: claims with a read then a write, so two threads can both see the duplicate free and both take it. */
internal object GetThenSetClaim : RangeProtocol {
    override fun <R> run(
        base: BaseJvmBuffer,
        block: (ByteBuffer) -> R,
    ): R {
        val seen = base.rangeSlot
        base.rangeSlot = RangeSlot.Held
        val claim: RangeDuplicate =
            when (seen) {
                is RangeSlot.Reusable -> seen
                RangeSlot.Unclaimed -> RangeSlot.Reusable(base.byteBuffer.duplicate())
                RangeSlot.Held -> {
                    RangeDuplicateFallbacks.count.incrementAndGet()
                    RangeDuplicate.Fresh(base.byteBuffer.duplicate())
                }
            }
        try {
            return block(claim.buffer)
        } finally {
            if (claim is RangeSlot.Reusable) base.rangeSlot = claim
        }
    }
}

/** Control: frees the duplicate before the copy has finished (a plain store ahead of the block), so another thread can claim it mid-copy. */
internal object ReleaseBeforeCopyEnds : RangeProtocol {
    override fun <R> run(
        base: BaseJvmBuffer,
        block: (ByteBuffer) -> R,
    ): R {
        val claim = base.claimRangeDuplicate()
        if (claim is RangeSlot.Reusable) base.rangeSlot = claim
        return block(claim.buffer)
    }
}

/**
 * Two or three threads copy ranges out of one base through [protocol], over the real [RangeSlot] and claim code (no I/O: the base
 * wraps a small direct ByteBuffer). The properties: at most one thread works through the stored duplicate at a time (every copy
 * reads exactly its own range, a repoint by a second user shows as a wrong byte or an exception); a release never loses the stored
 * duplicate and a lazy create leaves one (at quiescence the slot holds a [RangeSlot.Reusable], and at most one duplicate beyond the
 * counted fallbacks was ever made); a block that throws still releases; the base's position and limit never move.
 */
internal abstract class RangeSlotModel {
    protected abstract val protocol: RangeProtocol

    private val duplicatesMade = AtomicInteger()
    private val tick = AtomicInteger()
    private val fallbacksBefore = RangeDuplicateFallbacks.count.get()

    private inner class CountingBase(
        buffer: ByteBuffer,
    ) : BaseJvmBuffer(buffer) {
        override val byteBuffer: ByteBuffer
            get() {
                duplicatesMade.incrementAndGet()
                return super.byteBuffer
            }

        override fun slice(byteOrder: ByteOrder): PlatformBuffer = throw UnsupportedOperationException()

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): PlatformBuffer = throw UnsupportedOperationException()
    }

    private val base: BaseJvmBuffer =
        CountingBase(
            ByteBuffer.allocateDirect(SIZE).also {
                for (i in 0 until SIZE) it.put(i, i.toByte())
                it.position(3)
                it.limit(7)
            },
        ).also { duplicatesMade.set(0) }

    @Operation
    fun copyLow(): Boolean = copy(0)

    @Operation
    fun copyHigh(): Boolean = copy(4)

    @Operation
    fun copyThatThrows(): Boolean =
        try {
            protocol.run(base) { throw Boom() }
            false
        } catch (expected: Boom) {
            true
        }

    private fun copy(from: Int): Boolean =
        try {
            protocol.run(base) { dup ->
                (dup as Buffer).clear()
                dup.limit(from + LENGTH)
                dup.position(from)
                tick.incrementAndGet() // a point where another user of this duplicate may repoint it
                var ok = dup.get() == from.toByte()
                tick.incrementAndGet()
                for (i in 1 until LENGTH) ok = ok && dup.get() == (from + i).toByte()
                ok
            }
        } catch (wrong: RuntimeException) {
            false
        }

    @Validate
    fun slotKeptAndBaseUntouched() {
        val made = duplicatesMade.get()
        val fallbacks = (RangeDuplicateFallbacks.count.get() - fallbacksBefore).toInt()
        check(base.rangeSlot is RangeSlot.Reusable || made == 0) { "the stored duplicate was lost: ${base.rangeSlot}" }
        check(made - fallbacks <= 1) { "$made duplicates made for $fallbacks fallbacks: the lazy create ran more than once" }
        check(base.position() == 3 && base.limit() == 7) { "the base moved: ${base.position()}..${base.limit()}" }
    }

    protected fun options() =
        ModelCheckingOptions()
            .threads(2)
            .iterations(1)
            .invocationsPerIteration(20_000)
            .addCustomScenario {
                parallel {
                    thread { actor(RangeSlotModel::copyLow) }
                    thread { actor(RangeSlotModel::copyHigh) }
                }
            }.addCustomScenario {
                parallel {
                    thread {
                        actor(RangeSlotModel::copyLow)
                        actor(RangeSlotModel::copyLow)
                    }
                    thread {
                        actor(RangeSlotModel::copyHigh)
                        actor(RangeSlotModel::copyHigh)
                    }
                }
            }.addCustomScenario {
                parallel {
                    thread {
                        actor(RangeSlotModel::copyThatThrows)
                        actor(RangeSlotModel::copyLow)
                    }
                    thread {
                        actor(RangeSlotModel::copyHigh)
                        actor(RangeSlotModel::copyThatThrows)
                    }
                }
            }

    private class Boom : RuntimeException()

    private companion object {
        const val SIZE = 8
        const val LENGTH = 4
    }
}

/** The production claim and release: no interleaving breaks any of the five properties. */
internal class RangeSlotLincheckTest : RangeSlotModel() {
    override val protocol: RangeProtocol = RealRangeProtocol

    @Test
    fun noInterleavingBreaksTheSlot() {
        options().check(this::class)
    }
}

/** A claim by get then set must be caught: two threads take the one duplicate (or both lazily create). */
internal class RangeSlotGetThenSetClaimLincheckTest : RangeSlotModel() {
    override val protocol: RangeProtocol = GetThenSetClaim

    @Test
    fun theModelCheckerRejectsAClaimThatIsNotOneAtomicExchange() {
        val found = assertFails { options().check(this::class) }
        // The check ran and failed on the lazy create running twice (or on a copy that read the wrong bytes).
        val message = found.message.orEmpty()
        assertTrue("lazy create ran more than once" in message || "Invalid execution results" in message, message)
    }
}

/** A release before the copy has finished must be caught: a second claimant repoints the duplicate under the first. */
internal class RangeSlotEarlyReleaseLincheckTest : RangeSlotModel() {
    override val protocol: RangeProtocol = ReleaseBeforeCopyEnds

    @Test
    fun theModelCheckerRejectsAReleaseThatComesBeforeTheCopyEnds() {
        val found = assertFails { options().check(this::class) }
        // The check ran (not an unhooked class) and failed on a copy that read the wrong bytes.
        assertTrue("Invalid execution results" in found.message.orEmpty(), found.message)
    }
}
