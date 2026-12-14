package com.ditchoom.buffer

import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.UnsignedVarIntCodec
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [FrameDetector.frameSize] over a stream whose bytes arrive as runs: it answers from the bytes that have arrived, at
 * every cut of the frame, and copies nothing (it only peeks).
 */
@OptIn(InternalBufferApi::class)
class StreamProcessorFrameDetectionAcrossRunsTests {
    /** A frame is a 4-byte big-endian body length, then the body. */
    private object IntLengthFrames : FrameDetector {
        override fun frameSize(
            stream: StreamProcessor,
            baseOffset: Int,
        ): FrameSize =
            if (stream.available() - baseOffset < Int.SIZE_BYTES) {
                FrameSize.NeedsMoreData
            } else {
                FrameSize.declared(Int.SIZE_BYTES, stream.peekInt(baseOffset).toLong())
            }
    }

    private fun runOf(bytes: ByteArray): com.ditchoom.buffer.pool.ByteSegments {
        val buffer = BufferFactory.managed().allocate(bytes.size.bytes)
        buffer.writeBytes(bytes)
        buffer.resetForRead()
        return foreignByteSegments(listOf(buffer)) { }
    }

    private fun Long.describe(frame: FrameSize): Long = frame.foldTotal(declared = { it }, needsMoreData = { -1L }, unframed = { -2L })

    @Test
    fun aFramesSizeIsFoundAsSoonAsItsHeaderHasArrivedHoweverTheRunsCutIt() {
        val open = openSegmentCount()
        val frame = byteArrayOf(0, 0, 0, 5, 1, 2, 3, 4, 5)
        for (a in 1 until frame.size) {
            for (b in a until frame.size) {
                // The frame arrives as up to three appended runs, cut at a and b.
                val stream = StreamProcessor.create(BufferPool(defaultBufferSize = 64.bytes))
                val cuts = listOf(0, a, b, frame.size).distinct()
                var arrived = 0
                for (i in 0 until cuts.size - 1) {
                    stream.append(runOf(frame.copyOfRange(cuts[i], cuts[i + 1])))
                    arrived = cuts[i + 1]
                    val want = if (arrived < Int.SIZE_BYTES) -1L else 9L
                    assertEquals(want, 0L.describe(IntLengthFrames.frameSize(stream)), "cuts $cuts after $arrived bytes")
                }
                assertEquals(9, stream.available())
                stream.skip(9)
                assertEquals(open, openSegmentCount())
            }
        }
    }

    @Test
    fun aVarintLengthIsFoundAcrossRunsByPeekingBytes() {
        val open = openSegmentCount()
        val bytes = byteArrayOf(0x85.toByte(), 0x02) // 0x85 0x02 = 261
        for (cut in 0..bytes.size) {
            val stream = StreamProcessor.create(BufferPool(defaultBufferSize = 64.bytes))
            if (cut > 0) stream.append(runOf(bytes.copyOfRange(0, cut)))
            if (cut < bytes.size) stream.append(runOf(bytes.copyOfRange(cut, bytes.size)))
            // the varint's own width: 0x85 0x02 is two bytes
            assertEquals(2L, 0L.describe(UnsignedVarIntCodec.frameSize(stream, 0)), "cut $cut")
            assertEquals(261L, UnsignedVarIntCodec.peekInteger(stream, 0).fold({ it }, { -1L }, { -2L }), "cut $cut")
            stream.release()
        }
        assertEquals(open, openSegmentCount())
    }
}
