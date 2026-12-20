package com.ditchoom.buffer

import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong

/**
 * The claim state of a [BaseJvmBuffer]'s reusable range duplicate. [Unclaimed] until the first range copy, [Held] while a
 * copy runs on some thread, and the [Reusable] duplicate itself while it sits free. Claiming is one atomic exchange to
 * [Held]; releasing stores the [Reusable] back. A claimant that finds [Held] copies through a [Fresh] duplicate instead
 * and never stores it, so it cannot release the other thread's claim.
 */
internal sealed class RangeSlot {
    object Unclaimed : RangeSlot()

    object Held : RangeSlot()

    sealed class Duplicate(
        val buffer: ByteBuffer,
    ) : RangeSlot()

    class Reusable(
        buffer: ByteBuffer,
    ) : Duplicate(buffer)

    class Fresh(
        buffer: ByteBuffer,
    ) : Duplicate(buffer)
}

/** How many range copies found the reusable duplicate held by another thread and made a fresh one. Read by tests. */
internal object RangeDuplicateFallbacks {
    val count = AtomicLong()
}
