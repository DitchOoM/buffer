package com.ditchoom.buffer.codec

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.ThreadingMode
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Validate
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test

/**
 * Model checks the single-owner release of an [Encoded]: whatever the interleaving of hand-offs, closes and uses from
 * the encoder's and the consumer's threads, its links are given back exactly once, and a refusal is a typed one.
 *
 * Each run builds its own pool and its own message, whose give-back counts the calls, so no state outlives a run.
 */
class EncodedOwnershipLincheckTest {
    private val givenBack = AtomicInteger(0)

    private val encoded: Encoded =
        run {
            val chain = ChainedWriteBuffer(BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = 64))
            chain.writeLong(7L)
            chain.seal()
            Encoded.Single(chain) { givenBack.incrementAndGet() }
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
            .addCustomScenario {
                parallel {
                    thread { actor(::close) }
                    thread { actor(::close) }
                    thread { actor(::handOff) }
                }
            }.check(this::class)
    }
}
