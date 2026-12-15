package com.ditchoom.buffer.pool

// One thread: the word is a plain field and a compare-and-set is a compare and a store.
internal actual abstract class PooledState actual constructor(
    initial: Int,
    @Suppress("UNUSED_PARAMETER") shared: Boolean,
) {
    private var word: Int = initial

    actual fun loadState(): Int = word

    actual fun storeState(value: Int) {
        word = value
    }

    actual fun casState(
        expected: Int,
        value: Int,
    ): Boolean {
        if (word != expected) return false
        word = value
        return true
    }

    actual fun retireState() = Unit
}
