package com.ditchoom.buffer.pool

import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater

@OptIn(InternalBufferApi::class)
internal actual abstract class PooledState actual constructor(
    initial: Int,
    @Suppress("UNUSED_PARAMETER") shared: Boolean,
    memory: PlatformBuffer,
    lender: Lender,
) : CheckedBuffer(memory, lender, FIRST_TURN) {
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
