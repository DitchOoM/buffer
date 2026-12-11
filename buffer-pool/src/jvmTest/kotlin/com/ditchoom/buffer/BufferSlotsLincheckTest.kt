package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferSlots
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlin.test.Test

/**
 * Model checks [BufferSlots]: every buffer offered and accepted is either still cached, exactly
 * once and on the bucket it was offered to, or taken exactly once — under every interleaving.
 *
 * Slots are reused, so this is the ABA hazard a node-per-push stack never had. The pinned scenario
 * is the one that corrupts a stack whose heads carry only the top slot (no stamp): thread 1's
 * `take(0)` reads head `1` and its link `0`, then stalls while thread 2 takes both buffers, offers
 * one to bucket 1 (reusing slot `0`) and one to bucket 0 (reusing slot `1`). Bucket 0's head is
 * slot `1` again, so an unstamped CAS succeeds and installs the stale link `0` — a slot bucket 1
 * now owns. Slot `0` is then on two stacks, and its buffer can be handed out twice.
 */
@Param(name = "bucket", gen = IntGen::class, conf = "0:1")
class BufferSlotsLincheckTest {
    private val slots = BufferSlots(slotCount = 2, bucketCount = 2)

    private val tokens = Array(MAX_OFFERS) { BufferFactory.managed().allocate(1.bytes) }
    private val tokenBucket = AtomicIntegerArray(MAX_OFFERS)
    private val nextToken = AtomicInteger()
    private val accepted = AtomicIntegerArray(MAX_OFFERS)
    private val taken = AtomicIntegerArray(MAX_OFFERS)
    private val takenFromTheWrongBucket = AtomicInteger()

    @Operation
    fun offerTo(
        @Param(name = "bucket") bucket: Int,
    ) {
        val id = nextToken.getAndIncrement()
        if (id >= MAX_OFFERS) return
        tokenBucket.set(id, bucket)
        if (slots.offer(bucket, tokens[id])) accepted.incrementAndGet(id)
    }

    @Operation
    fun takeFrom(
        @Param(name = "bucket") bucket: Int,
    ) {
        val buffer = slots.take(bucket) ?: return
        val id = tokens.indexOfFirst { it === buffer }
        taken.incrementAndGet(id)
        if (tokenBucket.get(id) != bucket) takenFromTheWrongBucket.incrementAndGet()
    }

    /** Drains every bucket to count what is cached, then offers it back so the layout is unchanged. */
    @Validate
    fun everyAcceptedBufferIsCachedOrTakenExactlyOnce() {
        val cached = IntArray(MAX_OFFERS)
        for (bucket in 0 until 2) {
            val drained = generateSequence { slots.take(bucket) }.take(MAX_OFFERS + 1).toList()
            check(drained.size <= 2) { "bucket $bucket yielded ${drained.size} buffers from 2 slots" }
            for (buffer in drained) {
                val id = tokens.indexOfFirst { it === buffer }
                cached[id]++
                check(tokenBucket.get(id) == bucket) {
                    "buffer $id was offered to bucket ${tokenBucket.get(id)} but cached on $bucket"
                }
            }
            drained.asReversed().forEach { check(slots.offer(bucket, it)) { "a drained buffer found no slot" } }
        }
        check(takenFromTheWrongBucket.get() == 0) {
            "${takenFromTheWrongBucket.get()} take(s) returned another bucket's buffer"
        }
        for (id in 0 until MAX_OFFERS) {
            check(cached[id] + taken.get(id) == accepted.get(id)) {
                "buffer $id: accepted ${accepted.get(id)}x, but cached ${cached[id]}x and taken ${taken.get(id)}x"
            }
        }
    }

    @Test
    fun slotsAreNeverOnTwoStacks() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(3)
            .actorsBefore(2)
            .actorsAfter(1)
            .iterations(100)
            .invocationsPerIteration(5_000)
            .addCustomScenario {
                initial {
                    actor(::offerTo, 0)
                    actor(::offerTo, 0)
                }
                parallel {
                    thread { actor(::takeFrom, 0) }
                    thread {
                        actor(::takeFrom, 0)
                        actor(::takeFrom, 0)
                        actor(::offerTo, 1)
                        actor(::offerTo, 0)
                    }
                }
            }.check(this::class)
    }

    private companion object {
        const val MAX_OFFERS = 8
    }
}
