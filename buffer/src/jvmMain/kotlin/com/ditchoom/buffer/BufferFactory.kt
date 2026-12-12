@file:JvmName("BufferFactoryJvm")

package com.ditchoom.buffer

import java.nio.ByteBuffer

// =============================================================================
// v2 BufferFactory implementations
// =============================================================================

internal actual val defaultBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = DirectJvmBuffer(ByteBuffer.allocateDirect(size.toIntOrThrow()).order(byteOrder.toJava()))

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

internal actual val managedBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.allocate(size.toIntOrThrow()).order(byteOrder.toJava()))

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

internal actual val sharedBufferFactory: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer = DirectJvmBuffer(ByteBuffer.allocateDirect(size.toIntOrThrow()).order(byteOrder.toJava()))

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

private val deterministicFactoryInstance: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            // JVM 9+: use invokeCleaner on a direct ByteBuffer
            if (invokeCleanerFn != null) {
                return JvmDeterministicDirectJvmBuffer(
                    ByteBuffer.allocateDirect(size.toIntOrThrow()).order(byteOrder.toJava()),
                )
            }
            // JVM 8: fall back to Unsafe.allocateMemory + DirectByteBuffer
            return JvmDeterministicUnsafeJvmBuffer.allocate(size.toIntOrThrow(), byteOrder)
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

internal actual fun deterministicBufferFactory(threadConfined: Boolean): BufferFactory = deterministicFactoryInstance

actual fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer {
    // Try FFM first (JVM 21+ at runtime, even if compiled against jvmMain)
    tryWrapViaFfm(address, size, byteOrder)?.let { return it }

    // Fall back to Unsafe DirectByteBuffer reflection. wrapAsDirectByteBuffer throws an
    // UnsupportedOperationException with the underlying cause chained when reflection isn't
    // available — no need to manufacture our own generic message here.
    val byteBuffer = UnsafeMemory.wrapAsDirectByteBuffer(address, size)
    byteBuffer.order(byteOrder.toJava())
    return DirectJvmBuffer(byteBuffer)
}

/** Attempt to wrap via FFM (available on JVM 21+ at runtime). Returns null if FFM is not available. */
private fun tryWrapViaFfm(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer? =
    try {
        val memorySegmentClass = Class.forName("java.lang.foreign.MemorySegment")
        val ofAddress = memorySegmentClass.getMethod("ofAddress", Long::class.javaPrimitiveType)
        val reinterpret = memorySegmentClass.getMethod("reinterpret", Long::class.javaPrimitiveType)
        val asByteBuffer = memorySegmentClass.getMethod("asByteBuffer")

        val zeroSegment = ofAddress.invoke(null, address)
        val segment = reinterpret.invoke(zeroSegment, size.toLong())
        val byteBuffer = asByteBuffer.invoke(segment) as ByteBuffer
        byteBuffer.order(byteOrder.toJava())
        DirectJvmBuffer(byteBuffer)
    } catch (_: Exception) {
        null
    }

internal actual val emptyBufferFactory: BufferFactory get() = managedBufferFactory
