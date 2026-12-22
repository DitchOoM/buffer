package com.ditchoom.buffer

import sun.misc.Unsafe

/**
 * The one `sun.misc.Unsafe` of this process, found once. `theUnsafe` is a private static field and `Unsafe.getUnsafe()` refuses
 * callers outside the boot loader, so the field read is the only way to the instance: this is the single reflective lookup of the
 * Unsafe-based tiers (JDK 17 to 20, and Android). JDK 21 and later read the multi-release tier, which never touches Unsafe.
 * Null where the runtime has no `sun.misc.Unsafe` or does not let this code read it.
 */
internal object TheUnsafe {
    @Suppress("SwallowedException") // absent or inaccessible is the answer: callers degrade to unsupported
    val instance: Unsafe? =
        try {
            val field = Unsafe::class.java.getDeclaredField("theUnsafe")
            field.isAccessible = true
            field.get(null) as Unsafe
        } catch (e: ReflectiveOperationException) {
            null
        } catch (e: SecurityException) {
            null
        }
}
