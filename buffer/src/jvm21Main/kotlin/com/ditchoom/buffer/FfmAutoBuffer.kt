@file:Suppress("unused") // Loaded at runtime via multi-release JAR

package com.ditchoom.buffer

import java.lang.foreign.MemorySegment
import java.nio.ByteBuffer

/**
 * GC-managed FFM-backed PlatformBuffer for Java 21+.
 *
 * The native memory is collected by the garbage collector when no references remain: neither to this
 * buffer nor to its [byteBuffer], its [segment], or a view of one of them. Unlike [FfmBuffer], this
 * class does **not** implement [CloseableBuffer], because nothing closes this memory explicitly.
 *
 * This is the buffer returned by [BufferFactory.Default] on JVM 21+, providing the same
 * native-memory performance as [FfmBuffer] without requiring explicit lifecycle management.
 *
 * @param segment The MemorySegment of [byteBuffer]'s memory.
 * @param byteBuffer The ByteBuffer of that memory. Whoever takes it out of this buffer may keep nothing else, so it has to keep
 *   the memory alive by itself: [segment]'s own ByteBuffer does, one made from a bare address does not.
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

    /** No-op — memory is GC-managed. */
    override fun freeNativeMemory() {
        // no-op: GC-managed memory has no explicit free.
    }

    override fun tryWriteUtf8ToNative(text: CharSequence): Boolean {
        position(encodeUtf8ToNative(text, position(), limit(), segment.address()))
        return true
    }

    override fun tryWriteUtf8LenientToNative(text: CharSequence): Boolean {
        position(encodeUtf8LenientToNative(text, position(), limit(), segment.address()))
        return true
    }

    // Read mirror of tryWriteUtf8ToNative: decode UTF-8 straight off the segment's native address
    // instead of taking the direct-ByteBuffer decodeBufferLoop. Non-UTF-8 falls back to the base
    // CharsetDecoder path.
    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        val start = position()
        // The native decode reads raw memory with no per-byte bounds check, so an out-of-range length
        // would read past the segment — garbage, or a SIGSEGV once it crosses an unmapped page. Only
        // take the fast path when the whole [start, start+length) range is in bounds; otherwise fall
        // back to the base ByteBuffer path, which throws for the over-read exactly as it always has.
        if (charset == Charset.UTF8 && canReadUtf8FromNative(start, length)) {
            val decoded = decodeUtf8FromNative(segment.address(), start, start + length)
            position(start + length)
            return decoded
        }
        return super.readString(length, charset)
    }

    override fun slice(byteOrder: ByteOrder): PlatformBuffer {
        val slicedSegment = segment.asSlice(position().toLong(), remaining().toLong())
        return FfmSliceBuffer(slicedSegment, byteBuffer.slice().order(byteOrder.toJava()))
    }
}
