@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")

package com.ditchoom.buffer.pool

import kotlin.concurrent.Volatile
import kotlin.concurrent.compareAndSetField

/**
 * The word is a `@Volatile` field reached through Kotlin/Native's field-level atomic (`compareAndSetField`), so a pooled handle is
 * ONE object with its counters inside it, shared or not (an `AtomicInt` is a heap object there: 3 objects an acquire became 1).
 * That function is `internal` to the stdlib, which the suppression above reaches. If a Kotlin release removes or renames it this
 * file stops compiling on every native target at once; the fallback is an `AtomicInt` allocated only when `shared` (one object
 * more for a shared handle, none for an unshared one), which is what this file was before.
 */
internal actual abstract class PooledState actual constructor(
    initial: Int,
    shared: Boolean,
) {
    @Volatile
    private var word: Int = initial

    actual fun loadState(): Int = word

    actual fun storeState(value: Int) {
        word = value
    }

    actual fun casState(
        expected: Int,
        value: Int,
    ): Boolean = this::word.compareAndSetField(expected, value)
}
