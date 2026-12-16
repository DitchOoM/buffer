@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.sharedPoolRunsOut

/** How many runs of one size `BufferPool.io` has handed out and not had back. */
public class SizeClassRuns internal constructor(
    public val runSize: ByteCount,
    public val out: Int,
) {
    override fun toString(): String = "$out run(s) of $runSize"
}

/**
 * The runs of the shared pool (`BufferPool.io`) that are out, per size class. Idle runs, the ones the pool keeps warm for the
 * next taker, are not out and are never a leak.
 */
public class SharedPoolRuns internal constructor(
    public val classes: List<SizeClassRuns>,
) {
    /** The bytes those runs pin. */
    public val bytes: ByteCount get() = classes.sumOf { it.runSize.inWholeBytes * it.out }.bytes

    /** What is out here beyond [before], per size class: the runs a block took and did not give back. */
    public fun grownSince(before: SharedPoolRuns): List<SizeClassRuns> =
        classes.mapNotNull { now ->
            val was = before.classes.firstOrNull { it.runSize == now.runSize }?.out ?: 0
            if (now.out > was) SizeClassRuns(now.runSize, now.out - was) else null
        }
}

/** The shared pool's runs that are out now. Read from the pool's own counters; nothing is recorded on its hot path. */
public fun sharedPoolOut(): SharedPoolRuns = SharedPoolRuns(sharedPoolRunsOut().map { SizeClassRuns(it.runSize.bytes, it.out) })

/** `BufferPool.io` ended a block with runs out that were not out before it. */
public class SharedPoolLeak internal constructor(
    public val grown: List<SizeClassRuns>,
) : AssertionError("the shared pool has runs out that a block took and did not give back: " + grown.joinToString())

/**
 * For code that takes memory from `BufferPool.io` and cannot be handed a factory: fails with [SharedPoolLeak] when [block]
 * ends with more runs out than it began with. Runs another thread took meanwhile count, so run it where nothing else uses
 * the pool, and give back from other threads first ([TrackingBufferFactory.awaitReturned] or the block's own join).
 */
public fun <T> sharedPoolChecked(block: () -> T): T {
    val before = sharedPoolOut()
    val result = block()
    val grown = sharedPoolOut().grownSince(before)
    if (grown.isNotEmpty()) throw SharedPoolLeak(grown)
    return result
}

/** [sharedPoolChecked] for a suspending [block]. */
public suspend fun <T> suspendSharedPoolChecked(block: suspend () -> T): T {
    val before = sharedPoolOut()
    val result = block()
    val grown = sharedPoolOut().grownSince(before)
    if (grown.isNotEmpty()) throw SharedPoolLeak(grown)
    return result
}
