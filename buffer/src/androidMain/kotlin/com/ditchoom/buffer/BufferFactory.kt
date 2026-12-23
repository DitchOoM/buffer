@file:JvmName("BufferFactoryAndroid")

package com.ditchoom.buffer

import android.annotation.SuppressLint
import android.os.Build
import android.os.SharedMemory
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

private val deterministicFactoryInstance: BufferFactory =
    object : BufferFactory {
        override val allocatesNativeMemory: Boolean get() = true

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            // Tier 1 — `Unsafe.invokeCleaner` (host JVM 9+). The Android
            // source set is loaded both in production (real Android, ART
            // runtime) and in `testDebugUnitTest` / `testReleaseUnitTest`
            // (the Android Gradle Plugin's host-JVM-with-`android.jar`-stubs
            // unit-test environment that downstream library consumers use
            // for fast-feedback testing). On real ART, `invokeCleanerFn`
            // resolves to null because ART doesn't expose
            // `Unsafe.invokeCleaner` (per the comment in
            // `InvokeCleanerHelper.kt`), so device behavior falls through
            // to Tier 2 unchanged. On host JDK 9+ (notably JDK 21 where
            // the `(long, int)` `DirectByteBuffer` ctor used by Tier 2's
            // reflection no longer exists), Tier 1 succeeds and dodges
            // the broken reflection. Mirrors the JVM target's tiered
            // factory; without it, downstream consumers running their
            // Android source set against a modern host JDK hit
            // `UnsupportedOperationException` from Tier 2's
            // reflection lookup.
            if (invokeCleanerFn != null) {
                return AndroidDeterministicDirectJvmBuffer(
                    ByteBuffer.allocateDirect(size.toIntOrThrow()).order(byteOrder.toJava()),
                )
            }
            // Tier 2 — Unsafe.allocateMemory + DirectByteBuffer ctor
            // reflection. The path real Android devices take.
            return AndroidDeterministicUnsafeJvmBuffer.allocate(size.toIntOrThrow(), byteOrder)
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

internal actual fun deterministicBufferFactory(threadConfined: Boolean): BufferFactory = deterministicFactoryInstance

@SuppressLint("NewApi")
internal actual val sharedBufferFactory: BufferFactory =
    object : BufferFactory {
        // SharedMemory-backed buffers (ParcelableSharedMemoryBuffer) expose no NativeMemoryAccess; only the direct fallback does, which is
        // what every allocation gets where there is no SharedMemory.
        override val allocatesNativeMemory: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            val sizeBytes = size.toIntOrThrow()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && size > ByteCount.ZERO) {
                try {
                    val sharedMemory = SharedMemory.create(null, sizeBytes)
                    return ParcelableSharedMemoryBuffer(
                        sharedMemory.mapReadWrite().order(byteOrder.toJava()),
                        sharedMemory,
                    )
                } catch (_: Exception) {
                    // Fall back to direct allocation if SharedMemory fails
                }
            }
            return DirectJvmBuffer(ByteBuffer.allocateDirect(sizeBytes).order(byteOrder.toJava()))
        }

        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = HeapJvmBuffer(ByteBuffer.wrap(array).order(byteOrder.toJava()))
    }

actual fun PlatformBuffer.Companion.wrapNativeAddress(
    address: Long,
    size: Int,
    byteOrder: ByteOrder,
): PlatformBuffer {
    // Asked here, because ART ends the process when NewDirectByteBuffer gets either of the two; it throws nothing.
    checkCapacity(size)
    require(address != 0L || size == 0) { "Cannot wrap null address (0)" }
    // JNI NewDirectByteBuffer is the supported Android path; reflective
    // DirectByteBuffer(long, int) is hidden-API-gated on non-debuggable
    // test APKs from API 28+.
    //
    // On the host JVM (testDebugUnitTest / testReleaseUnitTest — the AGP
    // unit-test environment that loads the Android source set against
    // android.jar stubs), libditchoom_buffer_jni isn't on java.library.path
    // — it's only packaged for real Android ABIs. Surface that as
    // UnsupportedOperationException so callers can detect "wrap not available
    // here" without distinguishing Android-host-JVM from JS.
    //
    // JniDirectByteBufferAllocator's `init { System.loadLibrary(...) }` block
    // can fail in three observable ways depending on the call ordinal:
    //   - first call  → ExceptionInInitializerError (wrapping UnsatisfiedLinkError)
    //   - retries     → NoClassDefFoundError (class-init failed earlier)
    //   - direct .so resolution failure (rare) → UnsatisfiedLinkError
    // All three share LinkageError as their nearest common supertype.
    val byteBuffer =
        try {
            JniDirectByteBufferAllocator.newDirectByteBuffer(address, size)
        } catch (e: LinkageError) {
            throw UnsupportedOperationException(
                "wrapNativeAddress requires libditchoom_buffer_jni, which is not loadable on the " +
                    "current runtime (typically the AGP host-JVM unit-test environment). Use a " +
                    "real Android device or emulator via connectedAndroidTest for this code path.",
                e,
            )
        }
    byteBuffer.order(byteOrder.toJava())
    return DirectJvmBuffer(byteBuffer)
}

internal actual val emptyBufferFactory: BufferFactory get() = managedBufferFactory
