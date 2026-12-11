package com.ditchoom.buffer.codec

import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/**
 * A fixed set of slots holding idle instances of [T]: a CAS takes or returns one, so no node is
 * allocated per hand-off and an instance is never in two slots. A full pool drops the instance.
 */
@OptIn(ExperimentalAtomicApi::class)
internal class SlotPool<T : Any> {
    private val slots = Array(SLOT_COUNT) { AtomicReference<T?>(null) }

    /** An idle instance, or null when none is held. */
    fun poll(): T? {
        for (slot in slots) {
            val held = slot.load() ?: continue
            if (slot.compareAndSet(held, null)) return held
        }
        return null
    }

    /** Makes [idle] available to [poll]; dropped when every slot is taken. */
    fun offer(idle: T) {
        for (slot in slots) {
            if (slot.load() == null && slot.compareAndSet(null, idle)) return
        }
    }

    private companion object {
        const val SLOT_COUNT = 8
    }
}
