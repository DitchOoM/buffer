@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.RunRelease
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfRun
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsAppendShared
import com.ditchoom.buffer.pool.segmentsBegin
import com.ditchoom.buffer.pool.segmentsRunBytes
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunTotal
import com.ditchoom.buffer.pool.segmentsRunWindow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class SegmentRangeTests {
    /** The memory around a run is another run's or nobody's: a slice or a share of it stays inside. */
    @Test
    fun aRangeOutsideTheRunIsRefused() {
        val memory = BufferFactory.managed().allocate(64.bytes)
        memory.position(16)
        memory.setLimit(48)
        val segments = byteSegmentsOfRun(memory, RunRelease {})
        val handle = handleOf(segments)
        val target = segmentsBegin()
        val bad = listOf(0 to 33, 32 to 1, -1 to 1, -16 to 16, 1 to -1, 1 to Int.MAX_VALUE, Int.MAX_VALUE to 1)
        for ((from, length) in bad) {
            assertFailsWith<IndexOutOfBoundsException>("slice $from+$length") { segmentsRunSlice(handle, 0, from, length) }
            assertFailsWith<IndexOutOfBoundsException>("share $from+$length") { segmentsAppendShared(target, handle, 0, from, length) }
        }
        for (run in listOf(-1, 1, 3)) {
            assertFailsWith<IndexOutOfBoundsException>("run $run") { segmentsRunSlice(handle, run, 0, 1) }
            assertFailsWith<IndexOutOfBoundsException>("run $run") { segmentsAppendShared(target, handle, run, 0, 1) }
            assertFailsWith<IndexOutOfBoundsException>("run $run") { segmentsRunBytes(handle, run) }
            assertFailsWith<IndexOutOfBoundsException>("run $run") { segmentsRunWindow(handle, run, 0) }
        }
        assertEquals(0, segmentsRunTotal(target))
        segmentsAppendShared(target, handle, 0, 0, 32)
        assertEquals(32, segmentsRunBytes(target, 0))
        byteSegmentsOf(target).close()
        segments.close()
    }
}
