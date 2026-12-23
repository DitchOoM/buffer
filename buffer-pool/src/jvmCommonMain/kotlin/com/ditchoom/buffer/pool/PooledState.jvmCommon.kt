package com.ditchoom.buffer.pool

import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.CheckedReadBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater

@OptIn(InternalBufferApi::class)
internal actual abstract class PooledState actual constructor(
    initial: Int,
    memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
    ownTurn: Int,
) : CheckedBuffer(memory, lender, turn, ownTurn) {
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

@OptIn(InternalBufferApi::class)
internal actual abstract class ClaimedReadBuffer actual constructor(
    bytes: ReadBuffer,
) : CheckedReadBuffer(bytes, Lender.Itself, FIRST_TURN) {
    // An object: a second field updater is one more field named by reflection, and no platform buffer of the JVM is read-only.
    private val claimed = AtomicInteger(0)

    protected actual fun claim(): Boolean = claimed.compareAndSet(0, 1)
}
