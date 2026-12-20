package com.ditchoom.buffer

import java.nio.ByteBuffer

// Reflective field lookup; failure is an intentional degrade path (no native address), so the
// caught exception is deliberately not propagated.
@Suppress("SwallowedException", "TooGenericExceptionCaught")
private val addressField by lazy {
    try {
        java.nio.Buffer::class.java.getDeclaredField("address").apply {
            isAccessible = true
        }
    } catch (e: ReflectiveOperationException) {
        // Buffer.address is inaccessible without --add-opens; degrade to no native address.
        null
    } catch (e: RuntimeException) {
        // InaccessibleObjectException (Java 9+, not nameable from Java 8 classes): java.nio is not opened to this module;
        // or a SecurityManager forbids the reflective lookup. Degrade to no native address.
        null
    }
}

internal actual fun getDirectBufferAddress(buffer: ByteBuffer): Long =
    addressField?.getLong(buffer)
        ?: throw UnsupportedOperationException(
            "Cannot access native address. " +
                "This may require --add-opens java.base/java.nio=ALL-UNNAMED",
        )

/** The address of [buffer]'s index 0 when it is direct and the runtime can read it, else 0 (no exception, no allocation). */
internal fun directAddressOrZero(buffer: ByteBuffer): Long =
    if (buffer.isDirect &&
        UnsafeMemory.isSupported
    ) {
        addressField?.getLong(buffer) ?: 0L
    } else {
        0L
    }
