package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.stream.SegmentSink
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.SuspendingSegmentSink
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.stream.builder
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertSame

/**
 * One ingress: [StreamProcessor.append] of [ByteSegments], and a plain chunk through the `append(chunk)` extension.
 * A transform, or a class that wraps a processor by delegation, sees every byte whichever way it is handed in.
 */
@OptIn(InternalBufferApi::class)
class StreamTransformTests {
    private val data = ByteArray(12) { (0x30 + it).toByte() }

    private fun chunk(
        from: Int,
        to: Int,
    ): ReadBuffer {
        val buffer = BufferFactory.managed().allocate((to - from).bytes)
        for (i in from until to) buffer.writeByte(data[i])
        buffer.resetForRead()
        return buffer
    }

    private fun segments(vararg cuts: Int): ByteSegments {
        val bounds = listOf(0) + cuts.toList() + data.size
        val runs = (0 until bounds.size - 1).map { chunk(bounds[it], bounds[it + 1]) }
        return foreignByteSegments(runs) {}
    }

    /** What an observing transform saw, concatenated. */
    private class Seen {
        val bytes = ArrayList<Byte>()
        var runs = 0

        fun transform(): StreamTransform =
            StreamTransform.observing { run ->
                runs++
                for (i in run.position() until run.limit()) bytes += run.get(i)
            }
    }

    private fun drain(stream: StreamProcessor): ByteArray = ByteArray(stream.available()) { stream.readByte() }

    @Test
    fun aTransformSeesEveryByteThroughEveryWayIn() {
        val open = openSegmentCount()
        val seen = Seen()
        val stream = StreamProcessor.create(BufferPool(), transform = seen.transform())
        stream.append(segments(5)) // owned segments, two runs
        stream.append(chunk(0, 4)) // a ReadBuffer, the extension
        val sink: SegmentSink = stream
        sink.append(chunk(4, 12)) // the same extension through the interface
        stream.append(chunk(0, 0)) // nothing to read
        val expected = data + data.copyOfRange(0, 4) + data.copyOfRange(4, 12)
        assertContentEquals(expected, seen.bytes.toByteArray())
        assertEquals(4, seen.runs) // the empty chunk holds no run
        assertEquals(expected.size, stream.available())
        assertContentEquals(expected, drain(stream))
        stream.release()
        assertEquals(open, openSegmentCount())
    }

    @Test
    fun aWrapperByDelegationSeesEveryByteBecauseThereIsOneIngress() {
        val inner = StreamProcessor.create(BufferPool())
        var counted = 0
        val wrapper =
            object : StreamProcessor by inner {
                override fun append(segments: ByteSegments) {
                    counted += segments.size.toIntOrThrow()
                    inner.append(segments)
                }
            }
        wrapper.append(chunk(0, 5))
        wrapper.append(segments(3))
        val sink: SegmentSink = wrapper
        sink.append(chunk(0, 2))
        assertEquals(5 + data.size + 2, counted)
        assertEquals(counted, wrapper.available())
        wrapper.release()
    }

    @Test
    fun transformsComposeInTheOrderTheyAreWritten() {
        val order = ArrayList<String>()
        val a = StreamTransform.observing { order += "a" }
        val b = StreamTransform.observing { order += "b" }
        val stream = StreamProcessor.create(BufferPool(), transform = a then b)
        stream.append(chunk(0, 3))
        stream.append(segments(2, 7))
        // each stage takes the whole of an append (all its runs) before the next stage does
        assertEquals(listOf("a", "b", "a", "a", "a", "b", "b", "b"), order)
        assertEquals(3 + data.size, stream.available())
        stream.release()
    }

    @Test
    fun theBuilderComposesTransformsInOrderAndTheNoneTransformIsTransparent() {
        val order = ArrayList<String>()
        val stream =
            StreamProcessor
                .builder(BufferPool())
                .transform(StreamTransform.None)
                .transform(StreamTransform.observing { order += "first" })
                .transform(StreamTransform.observing { order += "second" })
                .build()
        stream.append(chunk(0, 4))
        assertEquals(listOf("first", "second"), order)
        assertContentEquals(data.copyOfRange(0, 4), drain(stream))
        stream.release()
        val none = StreamTransform.None
        assertSame(none, none then none)
    }

    @Test
    fun aStageOfYourOwnSeesEveryByteAndFinishAndReleaseReachTheProcessor() {
        var finished = 0
        var released = 0
        var size = 0L
        val mine =
            StreamTransform.of { next ->
                object : SegmentSink {
                    override fun append(segments: ByteSegments) {
                        size += segments.size.toIntOrThrow()
                        next.append(segments)
                    }

                    override fun finish() {
                        finished++
                        next.finish()
                    }

                    override fun release() {
                        released++
                        next.release()
                    }
                }
            }
        val stream = StreamProcessor.create(BufferPool(), transform = mine)
        stream.append(chunk(0, 6))
        stream.append(segments(4))
        stream.finish()
        assertEquals((6 + data.size).toLong(), size)
        stream.release()
        assertEquals(1, finished)
        assertEquals(1, released)
        assertEquals(0, stream.available())
    }

    @Test
    fun aSuspendingProcessorRunsTheSameTransformOverBothWaysIn() =
        runTest {
            val seen = Seen()
            val stream = StreamProcessor.builder(BufferPool()).transform(seen.transform()).buildSuspending()
            stream.append(chunk(0, 5))
            val sink: SuspendingSegmentSink = stream
            sink.append(chunk(5, 12))
            stream.append(segments(2))
            assertContentEquals(data + data, seen.bytes.toByteArray())
            assertEquals(data.size * 2, stream.available())
            stream.release()
        }

    @Test
    fun anAppendedChunkGoesBackToItsPoolWhenTheStreamHasReadPastIt() {
        val pool = BufferPool(defaultBufferSize = 64.bytes)
        val stream = StreamProcessor.create(pool)
        val pooled = pool.acquire(8.bytes)
        for (i in 0 until 8) pooled.writeByte(i.toByte())
        pooled.resetForRead()
        stream.append(pooled)
        assertEquals(8, stream.available())
        stream.skip(8)
        assertEquals(0, stream.available())
        assertEquals(1, pool.stats().currentPoolSize)
        stream.release()
    }

    @Test
    fun aChunkReadsTheSameWhetherTheProcessorHoldsItAsAChunkOrAsOneRunOfSegments() {
        // The plain processor holds chunks as they are; a delegating wrapper makes the extension hand it segments.
        for (cut in 1 until data.size) {
            val plain = StreamProcessor.create(BufferPool())
            val inner = StreamProcessor.create(BufferPool())
            val wrapped =
                object : StreamProcessor by inner {
                    override fun append(segments: ByteSegments) = inner.append(segments)
                }
            for (stream in listOf(plain, wrapped)) {
                stream.append(chunk(0, cut))
                stream.append(chunk(cut, data.size))
            }
            assertEquals(plain.available(), wrapped.available())
            assertEquals(plain.peekInt(2), wrapped.peekInt(2))
            assertEquals(plain.peekLong(1), wrapped.peekLong(1))
            assertEquals(plain.readShort(), wrapped.readShort())
            plain.skip(1)
            wrapped.skip(1)
            val a = plain.readBuffer(7)
            val b = wrapped.readBuffer(7)
            assertContentEquals(data.copyOfRange(3, 10), ByteArray(7) { a.readByte() })
            assertContentEquals(data.copyOfRange(3, 10), ByteArray(7) { b.readByte() })
            assertContentEquals(drain(plain), drain(wrapped))
            plain.release()
            wrapped.release()
        }
    }
}
