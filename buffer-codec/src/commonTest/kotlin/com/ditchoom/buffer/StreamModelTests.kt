package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.fail

/**
 * A stream processor is a list of bytes, whatever stores them and whatever its blocks do: random programs of appends, reads, peeks,
 * blocks inside blocks, throws and releases, run on both. A failure names the seed and the smallest program that still fails.
 *
 * These programs run on every platform. Their number is small, because Mocha and Karma end a test after 10 s, and a test must not
 * come near that on a slow machine. The JVM and native targets run many more of them: `StreamModelManyProgramsTests`.
 */
class StreamModelTests {
    @Test
    fun aStreamIsAListOfBytes() = everyProgramAgrees(1..PROGRAMS_EVERYWHERE)
}

/** How many programs every platform runs: the seeds from 1. */
internal const val PROGRAMS_EVERYWHERE = 500

/** Runs the program of each seed on a stream and on its model. */
internal fun everyProgramAgrees(seeds: IntRange) {
    for (seed in seeds) {
        if (failureOf(programOf(seed)) == null) continue
        val smallest = shrink(programOf(seed)) { failureOf(it) != null }
        fail("seed $seed: ${failureOf(smallest)}\n${smallest.steps.joinToString("\n")}\n$smallest")
    }
}

private fun failureOf(program: Program): String? =
    try {
        ModelRun(program).run()
        null
    } catch (e: ModelMismatch) {
        e.message
    }
