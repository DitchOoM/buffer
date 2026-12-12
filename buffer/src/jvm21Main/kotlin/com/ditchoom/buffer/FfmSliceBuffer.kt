@file:Suppress("unused") // Loaded at runtime via multi-release JAR

package com.ditchoom.buffer

import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

/**
 * Slice of an [FfmAutoBuffer] or an [FfmBuffer].
 *
 * The [byteBuffer] is a global-scope view of the slice's memory, created via
 * `MemorySegment.ofAddress(...).reinterpret(...)`. This makes it compatible with all
 * JDK APIs (Deflater, Inflater, CRC32, NIO channels) that reject ByteBuffers from
 * closeable sessions.
 *
 * [nativeAddress] and [nativeSize] check the segment's scope. A slice of a freeable [FfmBuffer]
 * (and every slice of it) shares the parent's lifetime, so its data operations throw
 * [IllegalStateException] once the parent is freed instead of touching freed memory. A slice of
 * an [FfmAutoBuffer] is unmanaged: its memory lives as long as the slice is reachable.
 *
 * Unlike [FfmBuffer], this class does **not** own the Arena and [freeNativeMemory] is a
 * no-op. The parent [FfmBuffer] is solely responsible for closing the Arena.
 *
 * @param segment Arena-scoped MemorySegment (retains scope for [nativeAddress] / [nativeSize]).
 * @param byteBuffer Global-scope ByteBuffer view for JDK API compatibility.
 */
class FfmSliceBuffer :
    BaseJvmBuffer,
    NativeMemoryAccess {
    val segment: MemorySegment

    constructor(segment: MemorySegment, byteBuffer: ByteBuffer) : super(byteBuffer) {
        this.segment = segment
    }

    /** A slice of [parent], sharing its lifetime (an [FfmBuffer]'s free flag, or unmanaged). */
    internal constructor(segment: MemorySegment, byteBuffer: ByteBuffer, parent: BaseJvmBuffer) :
        super(byteBuffer, parent) {
        this.segment = segment
    }

    override val nativeAddress: Long
        get() {
            checkScope()
            return segment.address()
        }

    override val nativeSize: Long
        get() {
            checkScope()
            return segment.byteSize()
        }

    private fun checkScope() {
        check(segment.scope().isAlive) { "FfmSliceBuffer used after parent Arena closed" }
    }

    /** No-op — this slice does not own the Arena. */
    override fun freeNativeMemory() {
        // no-op: the slice does not own the backing Arena.
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkScope()
        val sliced = segment.asSlice(position().toLong(), remaining().toLong())
        val globalView = MemorySegment.ofAddress(sliced.address()).reinterpret(sliced.byteSize())
        return FfmSliceBuffer(sliced, globalView.asByteBuffer().order(byteOrder.toJava()), this)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkScope()
        checkSliceRange(offset, length)
        val sliced = segment.asSlice(offset.toLong(), length.toLong())
        val globalView = MemorySegment.ofAddress(sliced.address()).reinterpret(sliced.byteSize())
        return FfmSliceBuffer(sliced, globalView.asByteBuffer().order(byteOrder.toJava()), this)
    }
}
