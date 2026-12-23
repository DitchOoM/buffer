package com.ditchoom.buffer

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSMutableData
import platform.Foundation.create
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** An `NSData` read in place, and a slice of it: reads end at the limit, with more of the same data behind it. */
class NSDataRangeTests {
    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    @Test
    fun aReadPastTheLimitIsRefused() {
        val data = NSMutableData.create(length = 256u)!!
        val problems = ArrayList<String>()
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            val whole = NSDataBuffer(data, order)
            whole.setLimit(LIMIT)
            problems += readsPastTheLimit("NSDataBuffer $order", whole, LIMIT)
            problems += readsPastTheLimit("NSDataBuffer slice $order", NSDataBuffer(data, order).slice(8, LIMIT), LIMIT)
        }
        assertEquals(emptyList(), problems)
    }

    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    @Test
    fun aLimitBelowThePositionLeavesNothing() {
        val data = NSMutableData.create(length = 256u)!!
        val problems = ArrayList<String>()
        val order = ByteOrder.BIG_ENDIAN
        for ((kind, bytes) in listOf(
            "NSDataBuffer" to NSDataBuffer(data, order),
            "its slice" to NSDataBuffer(data, order).slice(8, LIMIT),
        )) {
            bytes.position(LIMIT)
            bytes.setLimit(8)
            problems += pastTheLimit(kind, bytes, 8)
        }
        assertEquals(emptyList(), problems)
    }

    @OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
    @Test
    fun aSliceLiesInsideWhatItIsCutFrom() {
        val parent = MutableDataBuffer(NSMutableData.create(length = 64u)!!, ByteOrder.BIG_ENDIAN)
        for ((at, length) in listOf(0 to 65, 64 to 1, -1 to 4, 0 to -1, 8 to Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException>("$at, $length") { MutableDataBufferSlice(parent, at, length) }
        }
    }

    private companion object {
        const val LIMIT = 48
    }
}
