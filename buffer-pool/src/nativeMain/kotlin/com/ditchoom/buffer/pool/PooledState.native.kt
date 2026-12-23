package com.ditchoom.buffer.pool

import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.CheckedReadBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer

/**
 * The state is a slot in a [StateSlab] (public `AtomicLongArray`s): the handle holds an index and a generation, so it is ONE
 * object (3 objects an acquire became 1) without the stdlib's internal field-level atomic this file used to reach through
 * `@file:Suppress("INVISIBLE_MEMBER")`. [retireState] ends the slot's use; a handle used after that reads freed.
 */
@OptIn(InternalBufferApi::class)
internal actual abstract class PooledState actual constructor(
    initial: Int,
    memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
    ownTurn: Int,
) : CheckedBuffer(memory, lender, turn, ownTurn) {
    private val slot: Long = StateSlab.shared.alloc(initial)

    actual fun loadState(): Int = StateSlab.shared.load(slot)

    actual fun storeState(value: Int) = StateSlab.shared.store(slot, value)

    actual fun casState(
        expected: Int,
        value: Int,
    ): Boolean = StateSlab.shared.cas(slot, expected, value)

    actual fun retireState() = StateSlab.shared.retire(slot)
}

@OptIn(InternalBufferApi::class)
internal actual abstract class ClaimedReadBuffer actual constructor(
    bytes: ReadBuffer,
) : CheckedReadBuffer(bytes, Lender.Itself, FIRST_TURN) {
    private val slot: Long = StateSlab.shared.alloc(0)

    protected actual fun claim(): Boolean {
        val first = StateSlab.shared.cas(slot, 0, 1)
        if (first) StateSlab.shared.retire(slot)
        return first
    }
}
