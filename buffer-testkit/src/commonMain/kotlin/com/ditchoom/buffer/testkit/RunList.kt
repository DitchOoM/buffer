@file:OptIn(ExperimentalAtomicApi::class)

package com.ditchoom.buffer.testkit

import kotlin.concurrent.Volatile
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** The runs a [TrackingBufferFactory] remembers, newest first: added to from any thread, and swept of the ones given back. */
internal class RunList {
    private val head = AtomicReference<Runs>(Runs.End)
    private val sweeping = AtomicReference(Sweeping.No)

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

    /**
     * Forgets every run behind the newest that is not [open], by linking past it in place. Adding touches the head only, so runs
     * added meanwhile neither stop a sweep nor are lost to it. One sweep works at a time; a second answers at once. A reader that
     * stands on a forgotten run goes on from it to every run that is out.
     */
    fun sweep(open: (RunEntry) -> Boolean): Swept {
        if (!sweeping.compareAndSet(expectedValue = Sweeping.No, newValue = Sweeping.Now)) return Swept.Elsewhere
        try {
            var kept = 0
            var last = head.load()
            while (last is Runs.Cons) {
                kept++
                var next = last.next
                while (next is Runs.Cons && !open(next.run)) next = next.next
                last.next = next
                last = next
            }
            return Swept.Kept(kept)
        } finally {
            sweeping.store(Sweeping.No)
        }
    }
}

private enum class Sweeping { No, Now }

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
        next: Runs,
    ) : Runs {
        /** Written by the one sweep at work, read by anyone. */
        @Volatile
        var next: Runs = next
    }
}
