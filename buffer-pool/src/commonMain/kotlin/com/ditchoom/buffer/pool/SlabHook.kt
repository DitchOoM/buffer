package com.ditchoom.buffer.pool

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes

/**
 * Marks the slab-hook SPI: for OS plug-ins that must know where [BufferPool.io] memory lives (an io_uring
 * registered-buffer table, a `dispatch_data` map). Ordinary callers never need it.
 *
 * Public, not internal, because the plug-ins live in other repositories, and an internal annotation used across
 * repositories would hide a real contract.
 */
@RequiresOptIn(
    message = "A slab hook is a contract with the io pool: born and retiring must not block, and retiring must be answered.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION, AnnotationTarget.PROPERTY)
annotation class SlabHookApi

/**
 * Learns where the io pool's memory lives, and delays its release until the OS has dropped it.
 *
 * Only io_uring needs birth and death: a registered buffer table must never point at freed memory. The loop
 * registers on its own thread and calls [SlabRetired.retired] after it unregisters.
 */
@SlabHookApi
interface SlabHook {
    /** [slab] came into being, or was alive when this hook was attached. Called on any thread; must not block (queue the work). */
    fun born(slab: Slab)

    /** The pool wants to free [slab] (trim or idle cap). It frees the memory when [done] is called, on any thread, and not before. */
    fun retiring(
        slab: Slab,
        done: SlabRetired,
    )
}

/**
 * One 1 MiB slab of the io pool, as the hook sees it.
 *
 * A class rather than a bare index so that [address] needs no global lookup, and a slab of a private pool answers for
 * itself. Allocated only when a slab is born or replayed, never on the take/release path.
 */
@SlabHookApi
class Slab internal constructor(
    private val slab: IoSlab,
) {
    /** Stable while the slab lives: a registration-table slot. */
    val index: Int get() = slab.index

    /** Native start, page-aligned. 0 where it cannot be read: JS, and a JVM below 21 that does not open `java.nio`. */
    val address: Long get() = slab.address

    /** The slab's size: 1 MiB. */
    val size: ByteCount get() = slab.size.bytes

    override fun equals(other: Any?): Boolean = other is Slab && other.slab === slab

    override fun hashCode(): Int = index

    override fun toString(): String = "Slab(index=$index, address=$address, size=$size)"
}

/** Answers [SlabHook.retiring]: the OS no longer references the slab, so the pool may free it. Call once. */
@SlabHookApi
fun interface SlabRetired {
    fun retired()
}

/**
 * Attaches [hook] to the io pool and replays [SlabHook.born] for every live slab. One hook at a time; closing the
 * returned handle detaches it, and frees any slab still waiting for a [SlabRetired] answer.
 *
 * @throws IllegalArgumentException if this is not the io pool, the only pool with slabs
 * @throws IllegalStateException if a hook is already attached
 */
@SlabHookApi
fun BufferPool.attach(hook: SlabHook): AutoCloseable {
    require(this is IoBufferPool) { "only BufferPool.io has slabs to hook" }
    return attachHook(hook)
}

/**
 * Where each run of [this] lives, for fixed-buffer ops and `dispatch_data`: in a slab of [BufferPool.io] ([inSlab] with the
 * run's offset in the slab and its length), or foreign memory (an NW region, a Node buffer, a slice, another pool) lent to
 * [foreign]. Two lambdas rather than a result type, so walking the runs allocates nothing. A lent view is valid only
 * inside its call.
 */
@SlabHookApi
@OptIn(InternalBufferApi::class)
inline fun ByteSegments.forEachRunAt(
    inSlab: (slab: Slab, offset: Int, length: Int) -> Unit,
    foreign: (ReadBuffer) -> Unit,
) {
    val runs = segmentsRunCount(handle)
    var i = 0
    while (i < runs) {
        if (segmentsRunInSlab(handle, i)) {
            inSlab(segmentsRunSlab(handle, i), segmentsRunSlabOffset(handle, i), segmentsRunLength(handle, i))
        } else {
            foreign(segmentsRunView(handle, i))
        }
        i++
    }
}

@PublishedApi
internal fun segmentsRunInSlab(
    handle: Long,
    run: Int,
): Boolean = SegmentTable.ioRun(handle, run) != null

@SlabHookApi
@PublishedApi
internal fun segmentsRunSlab(
    handle: Long,
    run: Int,
): Slab = SegmentTable.ioRun(handle, run)!!.slab.view

@PublishedApi
internal fun segmentsRunSlabOffset(
    handle: Long,
    run: Int,
): Int = SegmentTable.ioRun(handle, run)!!.let { it.slabOffset + SegmentTable.runStartOf(handle, run) }

@PublishedApi
internal fun segmentsRunLength(
    handle: Long,
    run: Int,
): Int = SegmentTable.runLengthOf(handle, run)
