package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import kotlin.test.Test

/**
 * A thread that has released a pooled handle is refused when it uses it again, in every order of two threads releasing the
 * same handle. The use after free check reads a plain flag beside the word the release is claimed in; the thread that loses
 * the claim must not find the flag still down because the winner has not come to it yet.
 */
class UseAfterOwnReleaseLincheckTest {
    private val pool =
        BufferPool(
            threadingMode = ThreadingMode.MultiThreaded,
            maxPoolSize = 0,
            defaultBufferSize = 64.bytes,
            factory = BufferFactory.managed(),
        )
    private val chunk = pool.acquire(64.bytes) as PlatformBuffer
    private val slice: PlatformBuffer = chunk.slice()

    @Operation
    fun releaseTheSliceAndReadIt(): Boolean = releaseAndRead(slice)

    @Operation
    fun releaseTheChunkAndReadIt(): Boolean = releaseAndRead(chunk)

    private fun releaseAndRead(buffer: PlatformBuffer): Boolean {
        buffer.freeNativeMemory()
        val refused =
            try {
                buffer[0]
                false
            } catch (_: IllegalStateException) {
                true
            }
        check(refused) { "a released handle was read by a thread that had released it" }
        return true
    }

    @Test
    fun aReleasingThreadIsRefusedAfterwards() {
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(1)
            .actorsBefore(0)
            .actorsAfter(0)
            .iterations(20)
            .invocationsPerIteration(5_000)
            .addCustomScenario {
                parallel {
                    thread { actor(::releaseTheSliceAndReadIt) }
                    thread { actor(::releaseTheSliceAndReadIt) }
                }
            }.addCustomScenario {
                parallel {
                    thread { actor(::releaseTheChunkAndReadIt) }
                    thread { actor(::releaseTheChunkAndReadIt) }
                }
            }.check(this::class)
    }
}
