package com.ditchoom.buffer

import java.nio.ByteBuffer

/**
 * `Unsafe.invokeCleaner(ByteBuffer)`, which frees a direct buffer at once: JVM 9+ (this tier is 17 to 20; 21+ frees through FFM).
 * Null where there is no such call: Android's ART does not expose it, and a runtime image without `jdk.unsupported` has no Unsafe.
 */
internal expect val invokeCleanerFn: ((ByteBuffer) -> Unit)?

/** Whether `sun.misc.Unsafe` has the 5-argument `copyMemory(Object, long, Object, long, long)` on this platform. */
internal expect val unsafeArrayCopyAvailable: Boolean
