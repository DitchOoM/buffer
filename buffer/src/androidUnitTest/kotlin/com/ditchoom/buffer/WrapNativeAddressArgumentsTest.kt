package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * What ART's `NewDirectByteBuffer` ends the process for is refused before the call. The JNI library is not on this host, so an
 * argument that got past the check would be an [UnsupportedOperationException] here.
 */
class WrapNativeAddressArgumentsTest {
    @Test
    fun aSizeBelowZeroDoesNotReachTheNativeCall() {
        for (size in listOf(-1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("$size") { PlatformBuffer.wrapNativeAddress(ADDRESS, size) }
        }
    }

    @Test
    fun theNullAddressDoesNotReachTheNativeCall() {
        assertFailsWith<IllegalArgumentException> { PlatformBuffer.wrapNativeAddress(0L, 1) }
    }

    @Test
    fun whatIsAllowedGoesOnToTheNativeCall() {
        assertFailsWith<UnsupportedOperationException> { PlatformBuffer.wrapNativeAddress(ADDRESS, 0) }
        assertFailsWith<UnsupportedOperationException> { PlatformBuffer.wrapNativeAddress(0L, 0) }
    }

    private companion object {
        const val ADDRESS = 4096L
    }
}
