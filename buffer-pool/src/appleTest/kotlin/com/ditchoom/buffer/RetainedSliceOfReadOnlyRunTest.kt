@file:OptIn(ExperimentalForeignApi::class, BetaInteropApi::class, InternalBufferApi::class, UnsafeNumber::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.UnsafeNumber
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.Foundation.NSData
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * An Apple NW receive chunk is an [NSDataBuffer]: read-only, not a [PlatformBuffer]. A retained slice of a run over one used to cast
 * the slice to [PlatformBuffer] and crash. It is a [ReadBuffer] that releases its run's link when freed, and it keeps the run's
 * native address.
 */
class RetainedSliceOfReadOnlyRunTest {
    private fun chunk(text: String): NSDataBuffer {
        val bytes = text.encodeToByteArray()
        val data = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.convert()) }
        return NSDataBuffer(data, ByteOrder.BIG_ENDIAN)
    }

    @Test
    fun aRetainedSliceOfAnNsDataRunReadsAndReleasesOnce() {
        var released = 0
        val segments = foreignByteSegments(listOf(chunk("hello world")), { released++ })
        val handle = handleOf(segments)
        val slice = segmentsRunSlice(handle, 0, 1, 4)
        assertEquals("ello", slice.readText(4, Utf8.Strict))
        segments.close()
        assertEquals(0, released, "the slice still holds the run")
        slice.freeIfNeeded()
        slice.freeIfNeeded()
        assertEquals(1, released, "the run is released once, when the last holder lets go")
    }

    @Test
    fun theSliceKeepsTheRunsNativeAddress() {
        val whole = chunk("0123456789")
        val segments = foreignByteSegments(listOf(whole), { })
        val slice = segmentsRunSlice(handleOf(segments), 0, 3, 4)
        val access = assertNotNull(slice as? NativeMemoryAccess, "a read-only native run's slice exposes its address")
        assertEquals(whole.nativeAddress + 3, access.nativeAddress)
        assertEquals(4L, access.nativeSize)
        slice.freeIfNeeded()
        segments.close()
    }
}
