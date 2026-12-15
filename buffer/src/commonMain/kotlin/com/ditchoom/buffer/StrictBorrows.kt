@file:OptIn(ExperimentalAtomicApi::class)

package com.ditchoom.buffer

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmField

/**
 * The strict mode of borrowed bytes, for tests (socket's `:testkit` turns it on around a test). Off, every check below is one
 * static load and a branch not taken. On:
 * - a read of a [com.ditchoom.buffer.pool.ByteSegments] (`forEachRun`) or of a [LoopView] pins it (one atomic add before the
 *   generation check, one after the read), and a close, give-away or end of a pinned one throws [ReleasedWhileInUse] and
 *   gives nothing back, so a use racing a release on another thread is caught every time, not only when the generation check
 *   happens to see it;
 * - every `ByteSegments` opened records where ([OpenedHere]) and in which [epoch], so a test can name the ones still open.
 *
 * A plain field, not a constant: the testkit flips it per test. It is set before the traffic under test starts, so the
 * threads that read it are handed it by the same hand-offs that hand them the work.
 */
@InternalBufferApi
object StrictBorrows {
    @JvmField
    var enabled: Boolean = false

    /** Which strict run opened a value: a test lists only its own. */
    @JvmField
    var epoch: Int = 0

    private val failures = AtomicReference<List<Throwable>>(emptyList())

    /** Records [failure] for the test, which may not see the throw (it can happen on a loop thread). */
    fun failed(failure: Throwable) {
        while (true) {
            val seen = failures.load()
            if (failures.compareAndSet(seen, seen + failure)) return
        }
    }

    /** The failures recorded since the last call, and forgets them. */
    fun takeFailures(): List<Throwable> = failures.exchange(emptyList())
}

/**
 * Strict mode: borrowed bytes (a [com.ditchoom.buffer.pool.ByteSegments] being read, a loop callback's view) were released
 * while another use of them was still under way. The release did not give the memory back.
 */
class ReleasedWhileInUse(
    what: String,
) : IllegalStateException("$what was released while a read of it was still under way (strict mode)")

/** Where a value was opened, recorded in strict mode only; [epoch] is the strict run that opened it. */
class OpenedHere(
    val epoch: Int,
    what: String,
) : Throwable("$what opened here and never closed")
