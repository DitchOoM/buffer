@file:OptIn(ExperimentalAtomicApi::class)

package com.ditchoom.buffer.testkit

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** The runs a [TrackingBufferFactory] remembers, newest first: added to from any thread, and swept of the ones given back. */
internal class RunList {
    private val head = AtomicReference<Runs>(Runs.End)

    fun add(run: RunEntry) {
        while (true) {
            val seen = head.load()
            if (head.compareAndSet(seen, Runs.Cons(run, seen))) return
        }
    }

    inline fun forEach(action: (RunEntry) -> Unit) {
        var node = first()
        while (node is Runs.Cons) {
            action(node.run)
            node = node.next
        }
    }

    fun first(): Runs = head.load()

    /** Forgets every run that is not [open]. */
    fun sweep(open: (RunEntry) -> Boolean): Swept {
        val seen = head.load()
        val stillOut = ArrayList<RunEntry>()
        var node = seen
        while (node is Runs.Cons) {
            if (open(node.run)) stillOut += node.run
            node = node.next
        }
        var kept: Runs = Runs.End
        for (i in stillOut.indices.reversed()) kept = Runs.Cons(stillOut[i], kept)
        return if (head.compareAndSet(seen, kept)) Swept.Kept(stillOut.size) else Swept.Elsewhere
    }
}

/** What a sweep did. */
internal sealed interface Swept {
    /** It kept [runs] runs. */
    class Kept(
        val runs: Int,
    ) : Swept

    /** Another sweep is at work, which forgets what this one would have. */
    data object Elsewhere : Swept
}

internal sealed interface Runs {
    data object End : Runs

    class Cons(
        val run: RunEntry,
        val next: Runs,
    ) : Runs
}
