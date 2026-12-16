package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine

/**
 * Test doubles that let a test stop one caller at an exact step of a buffer copy and run another
 * caller there, so a race is replayed in one fixed order instead of being hoped for (issue #468).
 * Every method delegates to a real buffer; the hooks only observe, and may block or re-enter.
 */
open class CopyHooks {
    open fun afterRemaining(buffer: PlatformBuffer) {}

    open fun beforeSetPosition(buffer: PlatformBuffer) {}

    /** Fired after an absolute read of [buffer] at [index]: a copy that reads by index is stopped here. */
    open fun afterGet(
        buffer: PlatformBuffer,
        index: Int,
    ) {}

    open fun beforeSetLimit(buffer: PlatformBuffer) {}

    open fun afterWrite(buffer: PlatformBuffer) {}

    open fun onAllocate(size: Int) {}
}

class HookedBuffer(
    val inner: PlatformBuffer,
    private val hooks: CopyHooks,
) : PlatformBuffer by inner {
    // Stay opaque: the interop bridges unwrap a delegating buffer to its inner one, which would skip the hooks.
    override fun unwrap(): PlatformBuffer = this

    override fun remaining(): Int {
        val remaining = inner.remaining()
        hooks.afterRemaining(this)
        return remaining
    }

    override fun position(newPosition: Int) {
        hooks.beforeSetPosition(this)
        inner.position(newPosition)
    }

    override fun get(index: Int): Byte {
        val value = inner[index]
        hooks.afterGet(this, index)
        return value
    }

    override fun setLimit(limit: Int) {
        hooks.beforeSetLimit(this)
        inner.setLimit(limit)
    }

    override fun write(buffer: ReadBuffer) {
        inner.write(buffer)
        hooks.afterWrite(this)
    }
}

/** Hands out [HookedBuffer]s over real default buffers and remembers them in allocation order. */
class HookedFactory(
    private val hooks: CopyHooks,
) : BufferFactory {
    val allocated = mutableListOf<HookedBuffer>()

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        hooks.onAllocate(size.inWholeBytes.toInt())
        val buffer = HookedBuffer(BufferFactory.Default.allocate(size, byteOrder), hooks)
        allocated += buffer
        return buffer
    }

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = HookedBuffer(BufferFactory.Default.wrap(array, byteOrder), hooks)
}

/** Runs a suspend block that never suspends to completion from inside a plain (non-suspend) hook. */
fun <T> runNow(block: suspend () -> T): T {
    var outcome: Result<T>? = null
    block.startCoroutine(Continuation(EmptyCoroutineContext) { outcome = it })
    return checkNotNull(outcome) { "the block suspended; a hook can only run blocks that finish at once" }.getOrThrow()
}
