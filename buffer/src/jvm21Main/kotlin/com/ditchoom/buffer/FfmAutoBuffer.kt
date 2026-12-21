@file:Suppress("unused") // Loaded at runtime via multi-release JAR

package com.ditchoom.buffer

import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

/**
 * GC-managed FFM-backed PlatformBuffer for Java 21+.
 *
 * Uses [java.lang.foreign.Arena.ofAuto] — the native memory is collected by the garbage
 * collector when no references remain. Unlike [FfmBuffer], this class does **not** implement
 * [CloseableBuffer] because closing an auto arena throws [UnsupportedOperationException].
 *
 * This is the buffer returned by [BufferFactory.Default] on JVM 21+, providing the same
 * native-memory performance as [FfmBuffer] without requiring explicit lifecycle management.
 *
 * @param segment The MemorySegment backing this buffer (auto Arena scope).
 * @param byteBuffer A global-scope ByteBuffer view for JDK API compatibility.
 */
class FfmAutoBuffer(
    val segment: MemorySegment,
    byteBuffer: ByteBuffer,
) : BaseJvmBuffer(byteBuffer),
    NativeMemoryAccess {
    override val nativeAddress: Long
        get() = segment.address()

    override val nativeSize: Long
        get() = segment.byteSize()

    // Strict decode straight off the segment's native address, unless the text opens with ASCII: that takes the staged
    // route (bulk copy, then the JDK's intrinsified decode), 3x faster there than this per-byte loop.
    override fun decodeUtf8Native(
        start: Int,
        length: Int,
    ): String? =
        if (canReadUtf8FromNative(start, length) && !opensWithAscii(segment.address() + start, length)) {
            decodeUtf8FromNative(segment.address(), start, start + length)
        } else {
            null
        }

    /** No-op — memory is GC-managed via [java.lang.foreign.Arena.ofAuto]. */
    override fun freeNativeMemory() {
        // no-op: GC-managed memory has no explicit free.
    }

    override fun tryWriteUtf8LenientToNative(text: CharSequence): Boolean {
        position(encodeUtf8LenientToNative(text, position(), limit(), segment.address()))
        return true
    }

    override fun tryWriteUtf8StrictToNative(text: CharSequence): Boolean {
        position(encodeUtf8ToNative(text, position(), limit(), segment.address()))
        return true
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        val slicedSegment = segment.asSlice(position().toLong(), remaining().toLong())
        val globalView = MemorySegment.ofAddress(slicedSegment.address()).reinterpret(slicedSegment.byteSize())
        val sliceByteBuffer = globalView.asByteBuffer().order(byteOrder.toJava())
        return FfmSliceBuffer(slicedSegment, sliceByteBuffer)
    }

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        checkSliceRange(offset, length)
        val slicedSegment = segment.asSlice(offset.toLong(), length.toLong())
        val globalView = MemorySegment.ofAddress(slicedSegment.address()).reinterpret(slicedSegment.byteSize())
        return FfmSliceBuffer(slicedSegment, globalView.asByteBuffer().order(byteOrder.toJava()))
    }
}
