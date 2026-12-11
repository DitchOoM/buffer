package com.ditchoom.buffer.codec

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.ThreadingMode
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import org.jetbrains.lincheck.datastructures.forClasses
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

/**
 * Model checks the single-owner release of an [Encoded]: whatever the interleaving of hand-offs, closes and uses from
 * the encoder's and the consumer's threads, its links are given back exactly once, and a refusal is a typed one.
 *
 * Each run builds its own pool and its own message, whose give-back counts the calls, so no message outlives a run.
 */
class EncodedOwnershipLincheckTest {
    private val givenBack = AtomicInteger(0)

    private val encoded: Encoded =
        run {
            val chain = ChainedWriteBuffer(BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes))
            chain.writeLong(7L)
            chain.seal()
            Encoded.issue(chain, 8, 1) { givenBack.incrementAndGet() }
        }

    @Volatile
    private var closes = 0

    @Operation
    fun handOff(): String =
        try {
            encoded.handOff()
            "handed"
        } catch (refused: EncodedOwnershipException) {
            "refused"
        }

    @Operation
    fun close() {
        closes++
        encoded.close()
    }

    @Operation
    fun use(): String =
        try {
            encoded.forEachLink { }
            "used"
        } catch (released: EncodedReleasedException) {
            "released"
        }

    @Validate
    fun theLinksAreGivenBackExactlyOnceIfAnyCloseRan() {
        val calls = givenBack.get()
        check(if (closes > 0) calls == 1 else calls == 0) { "$closes close(s) gave the links back $calls time(s)" }
        encoded.close() // the slot table is global: free this run's slot so thousands of runs do not grow it
    }

    @Test
    fun handOffCloseAndUseFromTwoThreadsReleaseOnce() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(2)
            .actorsBefore(0)
            .actorsAfter(1)
            .iterations(200)
            .invocationsPerIteration(2_000)
            .addGuarantee(forClasses(LeaseTable::class.java.name).allMethods().treatAsAtomic())
            .addCustomScenario {
                parallel {
                    thread {
                        actor(::handOff)
                        actor(::close)
                    }
                    thread {
                        actor(::close)
                        actor(::use)
                    }
                }
            }.check(this::class)
    }

    @Test
    fun threeClosersAndAHandOffReleaseOnce() {
        ModelCheckingOptions()
            .threads(3)
            .actorsPerThread(1)
            .actorsBefore(0)
            .actorsAfter(0)
            .iterations(50)
            .invocationsPerIteration(2_000)
            .addGuarantee(forClasses(LeaseTable::class.java.name).allMethods().treatAsAtomic())
            .addCustomScenario {
                parallel {
                    thread { actor(::close) }
                    thread { actor(::close) }
                    thread { actor(::handOff) }
                }
            }.check(this::class)
    }
}

/**
 * Model checks the generation stamp: a stale handle, closed late by another thread after its slot was released and
 * given to a new message, must never release or disturb the new message.
 */
class EncodedStaleHandleLincheckTest {
    private val firstGivenBack = AtomicInteger(0)
    private val secondGivenBack = AtomicInteger(0)

    private fun sealedChain(): ChainedWriteBuffer {
        val chain = ChainedWriteBuffer(BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = 64.bytes))
        chain.writeLong(7L)
        chain.seal()
        return chain
    }

    // Built before the threads start: the chain's memory writes are not the model under check.
    private val spare = sealedChain()
    private val first = Encoded.issue(sealedChain(), 8, 1) { firstGivenBack.incrementAndGet() }

    @Volatile
    private var second: Encoded? = null

    /** The owner releases the first message and the slot goes straight to a new one. */
    @Operation
    fun releaseAndReuse() {
        first.close()
        second = Encoded.issue(spare, 8, 1) { secondGivenBack.incrementAndGet() }
    }

    /** Another thread, still holding a copy of the first handle, closes it. */
    @Operation
    fun closeStale() {
        first.close()
    }

    @Operation
    fun readStale(): String =
        try {
            first.forEachLink { }
            "read"
        } catch (released: EncodedReleasedException) {
            "released"
        }

    @Validate
    fun theNewMessageIsUntouchedAndTheFirstWasGivenBackOnce() {
        check(firstGivenBack.get() <= 1) { "the first message was given back ${firstGivenBack.get()} times" }
        val reused = second
        if (reused != null) {
            check(secondGivenBack.get() == 0) { "a stale close released the new message" }
            check(reused.ownership == Encoded.Ownership.Encoder) { "the new message is ${reused.ownership}" }
            reused.close()
        }
        first.close() // the slot table is global: free this run's slots so thousands of runs do not grow it
    }

    @Test
    fun aLateStaleCloseNeverReleasesTheMessageThatReusedTheSlot() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(2)
            .actorsBefore(0)
            .actorsAfter(0)
            .iterations(1)
            .invocationsPerIteration(3_000)
            .addGuarantee(forClasses(LeaseTable::class.java.name).allMethods().treatAsAtomic())
            .addCustomScenario {
                parallel {
                    thread { actor(::releaseAndReuse) }
                    thread {
                        actor(::closeStale)
                        actor(::readStale)
                    }
                }
            }.check(this::class)
    }
}
