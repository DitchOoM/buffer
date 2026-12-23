package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferWrapper
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A chunk the stream hands to `onOutput` belongs to the caller, who frees it; a chunk the stream allocated and never handed over
 * (no output was produced) is freed by the stream. Nothing from the factory is left outstanding once the caller has freed its own.
 */
class OutputChunkOwnershipTests {
    private class Refused : RuntimeException()

    /** Refuses the allocation or the write of a buffer with these numbers, counted from 1. */
    private class CountingFactory(
        private val refusedAllocation: Int = 0,
        private val refusedWrite: Int = 0,
    ) : BufferFactory {
        val outstanding = mutableSetOf<Counted>()
        var allocated = 0
        var written = 0
        override val allocatesNativeMemory: Boolean = false

        override fun allocate(
            size: ByteCount,
            byteOrder: ByteOrder,
        ): PlatformBuffer {
            if (++allocated == refusedAllocation) throw Refused()
            return Counted(BufferFactory.managed().allocate(size, byteOrder), this).also { outstanding += it }
        }

        @Suppress("NoByteArrayInProd")
        override fun wrap(
            array: ByteArray,
            byteOrder: ByteOrder,
        ): PlatformBuffer = Counted(BufferFactory.managed().wrap(array, byteOrder), this).also { outstanding += it }

        class Counted(
            val inner: PlatformBuffer,
            val owner: CountingFactory,
        ) : PlatformBuffer by inner,
            BufferWrapper {
            override fun wrapped(): PlatformBuffer = inner

            override fun write(buffer: ReadBuffer) {
                if (++owner.written == owner.refusedWrite) throw Refused()
                inner.write(buffer)
            }

            override fun freeNativeMemory() {
                check(owner.outstanding.remove(this)) { "freed twice" }
                inner.freeNativeMemory()
            }
        }
    }

    private fun bytesOf(n: Int) = ByteArray(n) { (it % 7).toByte() }

    private fun ReadBuffer.drain(into: MutableList<Byte>) {
        while (hasRemaining()) into += readByte()
    }

    @Test
    fun compressorLeavesNothingOutstandingOnceItsChunksAreFreed() {
        if (!supportsSyncCompression) return
        val factory = CountingFactory()
        val z =
            StreamingCompressor.create(
                algorithm = CompressionAlgorithm.Raw,
                bufferFactory = factory,
                outputBufferSize = 4096.bytes,
            )
        val sink: (ReadBuffer) -> Unit = { (it as PlatformBuffer).freeNativeMemory() }
        repeat(3) {
            z.compress(bytesOf(100_000).toBuffer(), sink)
            z.flush(sink)
        }
        z.close()
        assertEquals(0, factory.outstanding.size, "${factory.outstanding.size} of ${factory.allocated} chunks outstanding")
    }

    @Test
    fun decompressorLeavesNothingOutstandingOnceItsChunksAreFreed() {
        if (!supportsSyncCompression) return
        val data = bytesOf(100_000)
        val deflated = rawDeflateSyncFlushed(data)
        val factory = CountingFactory()
        val z =
            StreamingDecompressor.create(
                algorithm = CompressionAlgorithm.Raw,
                bufferFactory = factory,
                outputBufferSize = 4096.bytes,
            )
        val got = mutableListOf<Byte>()
        val sink: (ReadBuffer) -> Unit = {
            it.drain(got)
            (it as PlatformBuffer).freeNativeMemory()
        }
        repeat(3) {
            got.clear()
            z.decompress(deflated.toBuffer(), sink)
            z.flush(sink)
            assertContentEquals(data, got.toByteArray())
            z.reset()
        }
        z.close()
        assertEquals(0, factory.outstanding.size, "${factory.outstanding.size} of ${factory.allocated} chunks outstanding")
    }

    /** The stripped-tail shape of RFC 7692: the body, then the empty block that produces no output. */
    @Test
    fun aCallThatProducesNoOutputLeavesNothingOutstanding() {
        if (!supportsSyncCompression) return
        val data = bytesOf(10_000)
        val deflated = rawDeflateSyncFlushed(data)
        val body = deflated.copyOf(deflated.size - 4)
        val tail = byteArrayOf(0, 0, -1, -1)
        val factory = CountingFactory()
        val z =
            StreamingDecompressor.create(
                algorithm = CompressionAlgorithm.Raw,
                bufferFactory = factory,
                outputBufferSize = 4096.bytes,
            )
        val got = mutableListOf<Byte>()
        val sink: (ReadBuffer) -> Unit = {
            it.drain(got)
            (it as PlatformBuffer).freeNativeMemory()
        }
        repeat(5) {
            z.decompress(body.toBuffer(), sink)
            z.decompress(tail.toBuffer(), sink)
        }
        z.close()
        assertEquals(0, factory.outstanding.size, "${factory.outstanding.size} of ${factory.allocated} chunks outstanding")
    }

    /** The result grows from 16 bytes and is cut to its size at the end: whichever step fails, each buffer goes back once. */
    @Test
    fun aResultThatCannotBeMadeLeavesNothingOutstanding() =
        runTest {
            val data = bytesOf(100_000)
            val zlib = compressAsync(data.toBuffer(), CompressionAlgorithm.Deflate).let { z -> ByteArray(z.remaining()) { z.readByte() } }
            for (expected in listOf(0, 16, data.size)) {
                suspend fun run(factory: CountingFactory) =
                    decompressAsync(zlib.toBuffer(), CompressionAlgorithm.Deflate, factory, expectedOutputSize = expected.bytes)

                val whole = CountingFactory()
                val result = run(whole)
                assertEquals<Set<PlatformBuffer>>(setOf(result), whole.outstanding, "expected size $expected: only the result is left")
                val got = mutableListOf<Byte>()
                result.drain(got)
                assertContentEquals(data, got.toByteArray())

                for (n in 1..whole.allocated) {
                    val factory = CountingFactory(refusedAllocation = n)
                    assertFailsWith<Refused>("expected size $expected, allocation $n") { run(factory) }
                    assertEquals(0, factory.outstanding.size, "expected size $expected, allocation $n refused")
                }
                for (n in 1..whole.written) {
                    val factory = CountingFactory(refusedWrite = n)
                    assertFailsWith<Refused>("expected size $expected, write $n") { run(factory) }
                    assertEquals(0, factory.outstanding.size, "expected size $expected, write $n refused")
                }
            }
        }

    private fun ByteArray.toBuffer(): ReadBuffer = BufferFactory.managed().wrap(this)

    private fun rawDeflateSyncFlushed(data: ByteArray): ByteArray {
        val out = mutableListOf<Byte>()
        val z = StreamingCompressor.create(algorithm = CompressionAlgorithm.Raw, bufferFactory = BufferFactory.managed())
        val sink: (ReadBuffer) -> Unit = { it.drain(out) }
        z.compress(data.toBuffer(), sink)
        z.flush(sink)
        z.close()
        return out.toByteArray()
    }
}
