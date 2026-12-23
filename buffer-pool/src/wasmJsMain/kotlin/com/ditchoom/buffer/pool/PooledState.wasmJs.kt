package com.ditchoom.buffer.pool

import com.ditchoom.buffer.CheckedBuffer
import com.ditchoom.buffer.CheckedReadBuffer
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.Lender
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer

// One thread: the word is a plain field and a compare-and-set is a compare and a store.
@OptIn(InternalBufferApi::class)
internal actual abstract class PooledState actual constructor(
    initial: Int,
    memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
    ownTurn: Int,
) : CheckedBuffer(memory, lender, turn, ownTurn) {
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

@OptIn(InternalBufferApi::class)
internal actual abstract class ClaimedReadBuffer actual constructor(
    bytes: ReadBuffer,
) : CheckedReadBuffer(bytes, Lender.Itself, FIRST_TURN) {
    private var claimed = false

    protected actual fun claim(): Boolean = !claimed.also { claimed = true }
}
