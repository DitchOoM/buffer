package com.ditchoom.buffer.pool

/**
 * The state is a slot in a [StateSlab] (public `AtomicLongArray`s): the handle holds an index and a generation, so it is ONE
 * object (3 objects an acquire became 1) without the stdlib's internal field-level atomic this file used to reach through
 * `@file:Suppress("INVISIBLE_MEMBER")`. [retireState] ends the slot's use; a handle used after that reads freed.
 */
internal actual abstract class PooledState actual constructor(
    initial: Int,
    @Suppress("UNUSED_PARAMETER") shared: Boolean,
) {
    private val slot: Long = StateSlab.shared.alloc(initial)

    actual fun loadState(): Int = StateSlab.shared.load(slot)

    actual fun storeState(value: Int) = StateSlab.shared.store(slot, value)

    actual fun casState(
        expected: Int,
        value: Int,
    ): Boolean = StateSlab.shared.cas(slot, expected, value)

    actual fun retireState() = StateSlab.shared.retire(slot)
}
