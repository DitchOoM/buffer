@file:Suppress("unused") // Loaded at runtime via multi-release JAR

package com.ditchoom.buffer

import java.lang.foreign.Arena
import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

/**
 * FFM-backed PlatformBuffer for Java 21+.
 *
 * Uses [Arena.ofShared] for deterministic native memory management. When [freeNativeMemory]
 * is called, the Arena is closed and the native memory is freed immediately from any thread —
 * no GC/Cleaner dependency.
 *
 * The ByteBuffer view is created from a global-scope reinterpretation of the segment address,
 * making it compatible with all JDK APIs (Deflater, Inflater, CRC32, NIO). The shared Arena
 * still owns the memory; the global-scope ByteBuffer is just a view.
 *
 * This transparently replaces [DirectJvmBuffer] on JVM 21+ via the multi-release JAR.
 * All buffer operations are inherited from [BaseJvmBuffer] via the ByteBuffer view.
 *
 * @param arena The shared FFM Arena that owns the native memory. Closed by [freeNativeMemory].
 * @param segment The MemorySegment backing this buffer (shared Arena scope).
 * @param byteBuffer A global-scope ByteBuffer view for JDK API compatibility.
 */
class FfmBuffer private constructor(
    private val arena: Arena,
    val segment: MemorySegment,
    byteBuffer: ByteBuffer,
    // The global-scope view outlives the Arena, so BaseJvmBuffer checks this flag on every data
    // operation: after freeNativeMemory they throw IllegalStateException instead of touching
    // freed memory.
    private val freeFlag: Lifetime.FreeFlag,
) : BaseJvmBuffer(byteBuffer, null, freeFlag),
    NativeMemoryAccess,
    CloseableBuffer {
    constructor(arena: Arena, segment: MemorySegment, byteBuffer: ByteBuffer) :
        this(arena, segment, byteBuffer, Lifetime.FreeFlag())

    override val isFreed: Boolean
        get() = !arena.scope().isAlive

    /** The native memory address of the FFM MemorySegment. Throws [IllegalStateException] once freed. */
    override val nativeAddress: Long
        get() {
            checkAlive()
            return segment.address()
        }

    /** The size of the native memory region in bytes. Throws [IllegalStateException] once freed. */
    override val nativeSize: Long
        get() {
            checkAlive()
            return segment.byteSize()
        }

    /**
     * Frees the native memory by closing the Arena. Afterwards every data operation, [nativeAddress],
     * [nativeSize], [resetForRead], [resetForWrite] and [slice] throw [IllegalStateException], and so
     * does every data operation on this buffer's slices ([FfmSliceBuffer]).
     *
     * This method is idempotent — calling it multiple times is safe.
     */
    override fun freeNativeMemory() {
        if (arena.scope().isAlive) {
            // Closed first: a confined Arena closed from the wrong thread throws and stays alive.
            arena.close()
            freeFlag.free()
        }
    }

    override fun resetForRead() {
        checkAlive()
        super.resetForRead()
    }

    // Strict decode straight off the segment's native address, unless the text opens with ASCII: that takes the staged
    // route (bulk copy, then the JDK's intrinsified decode), 3x faster there than this per-byte loop. (a freed segment is never read).
    override fun decodeUtf8Native(
        start: Int,
        length: Int,
    ): String? =
        if (!isFreed && canReadUtf8FromNative(start, length) && !opensWithAscii(segment.address() + start, length)) {
            decodeUtf8FromNative(segment.address(), start, start + length)
        } else {
            null
        }

    override fun resetForWrite() {
        checkAlive()
        super.resetForWrite()
    }

    override fun tryWriteUtf8LenientToNative(text: CharSequence): Boolean {
        // Same freed-segment guard as the strict twin above.
        if (isFreed) return false
        position(encodeUtf8LenientToNative(text, position(), limit(), segment.address()))
        return true
    }

    override fun tryWriteUtf8StrictToNative(text: CharSequence): Boolean {
        if (isFreed) return false
        position(encodeUtf8ToNative(text, position(), limit(), segment.address()))
        return true
    }

    /**
     * Returns an [FfmSliceBuffer] with a global-scope ByteBuffer view. The slice keeps the
     * arena-scoped segment, so it throws once this buffer is freed.
     */
    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        checkAlive()
        val slicedSegment = segment.asSlice(position().toLong(), remaining().toLong())
        val globalView = MemorySegment.ofAddress(slicedSegment.address()).reinterpret(slicedSegment.byteSize())
        val sliceByteBuffer = globalView.asByteBuffer().order(byteOrder.toJava())
        return FfmSliceBuffer(slicedSegment, sliceByteBuffer, this)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkAlive()
        checkSliceRange(offset, length)
        val slicedSegment = segment.asSlice(offset.toLong(), length.toLong())
        val globalView = MemorySegment.ofAddress(slicedSegment.address()).reinterpret(slicedSegment.byteSize())
        return FfmSliceBuffer(slicedSegment, globalView.asByteBuffer().order(byteOrder.toJava()), this)
    }
}
