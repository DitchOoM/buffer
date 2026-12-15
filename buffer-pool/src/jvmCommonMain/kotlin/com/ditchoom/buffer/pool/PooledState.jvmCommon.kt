package com.ditchoom.buffer.pool

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater

internal actual abstract class PooledState actual constructor(
    initial: Int,
    @Suppress("UNUSED_PARAMETER") shared: Boolean,
) {
    // Public in the bytecode because the updater below reaches it from the companion class; `internal` keeps it out of Kotlin's API.
    @Volatile
    @JvmField
    internal var word: Int = initial

    actual fun loadState(): Int = word

    // A release store: the owner thread's write, with no StoreLoad fence that a volatile store would add.
    actual fun storeState(value: Int) = UPDATER.lazySet(this, value)

    actual fun casState(
        expected: Int,
        value: Int,
    ): Boolean = UPDATER.compareAndSet(this, expected, value)

    actual fun retireState() = Unit

    private companion object {
        val UPDATER: AtomicIntegerFieldUpdater<PooledState> =
            AtomicIntegerFieldUpdater.newUpdater(PooledState::class.java, "word")
    }
}
