package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.fail

/**
 * A stream processor is a list of bytes, whatever stores them and whatever its blocks do: random programs of appends, reads, peeks,
 * blocks inside blocks, throws and releases, run on both. A failure names the seed and the smallest program that still fails.
 */
class StreamModelTests {
    private fun failureOf(program: Program): String? =
        try {
            ModelRun(program).run()
            null
        } catch (e: ModelMismatch) {
            e.message
        }

    @Test
    fun aStreamIsAListOfBytes() {
        for (seed in 1..PROGRAMS) {
            if (failureOf(programOf(seed)) == null) continue
            val smallest = shrink(programOf(seed)) { failureOf(it) != null }
            fail("seed $seed: ${failureOf(smallest)}\n${smallest.steps.joinToString("\n")}\n$smallest")
        }
    }

    private companion object {
        const val PROGRAMS = 2500
    }
}
