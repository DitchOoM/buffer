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
            // Unsafe.invokeCleaner frees the direct buffer at once. Without sun.misc.Unsafe (jdk.unsupported not in the runtime
            // image) there is no deterministic free on this tier: JDK 21+ gets it from FFM, through the multi-release jar.
            checkNotNull(invokeCleanerFn) { "Deterministic buffers need sun.misc.Unsafe.invokeCleaner, which this JVM does not offer" }
            return JvmDeterministicDirectJvmBuffer(
                ByteBuffer.allocateDirect(size.toIntOrThrow()).order(byteOrder.toJava()),
            )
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
    // This tier is JDK 17 to 20 (21+ reads the multi-release tier, which wraps through MemorySegment). wrapAsDirectByteBuffer
    // throws an UnsupportedOperationException with the underlying cause chained when the JVM keeps java.nio closed.
    val byteBuffer = UnsafeMemory.wrapAsDirectByteBuffer(address, size)
    byteBuffer.order(byteOrder.toJava())
    return DirectJvmBuffer(byteBuffer)
}

internal actual val emptyBufferFactory: BufferFactory get() = managedBufferFactory
