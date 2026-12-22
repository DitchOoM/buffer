package com.ditchoom.buffer

import sun.misc.Unsafe

/**
 * Whether this JVM refuses sun.misc.Unsafe's memory-access methods (`--sun-misc-unsafe-memory-access=deny`, JEP 471/498). The jvmFfmTest
 * lane denies them on JDK 23 and later to prove the multi-release tier makes no such call; the tests that exist to benchmark
 * Unsafe itself have nothing to measure there and are skipped.
 */
internal fun unsafeMemoryAccessDenied(): Boolean =
    try {
        val field = Unsafe::class.java.getDeclaredField("theUnsafe")
        field.isAccessible = true
        val unsafe = field.get(null) as Unsafe
        unsafe.freeMemory(unsafe.allocateMemory(1))
        false
    } catch (_: UnsupportedOperationException) {
        true
    }

/** Skips the calling test where [unsafeMemoryAccessDenied]. */
internal fun assumeUnsafeMemoryAccessAllowed() {
    org.junit.Assume.assumeFalse("sun.misc.Unsafe memory access is denied", unsafeMemoryAccessDenied())
}
