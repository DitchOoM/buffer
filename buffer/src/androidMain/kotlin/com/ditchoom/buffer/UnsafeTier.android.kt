package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * ART's `sun.misc.Unsafe` has no `invokeCleaner`, so on a device this is null and deterministic buffers allocate natively
 * (BufferFactory). A host JVM unit test of the Android source set (`testDebugUnitTest`) runs on a desktop JDK that does have it,
 * and the call cannot be compiled against android.jar, so it is looked up by name. Listed in the reflection check as an exception.
 */
internal actual val invokeCleanerFn: ((ByteBuffer) -> Unit)? =
    try {
        TheUnsafe.instance?.let { unsafe ->
            val method = unsafe.javaClass.getMethod("invokeCleaner", ByteBuffer::class.java)
            val cleaner: (ByteBuffer) -> Unit = { buffer -> method.invoke(unsafe, buffer) }
            cleaner
        }
    } catch (_: ReflectiveOperationException) {
        null
    }

/** ART ships only the 3-argument pointer-to-pointer `copyMemory`. */
internal actual val unsafeArrayCopyAvailable: Boolean = false
