package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.writeBytes
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The decompressor of a browser, which also runs on Node: its life is that of every other one. */
class BrowserDecompressorTests {
    private val plain = ByteArray(300) { (it % 13).toByte() }

    private fun ByteArray.toBuffer(): ReadBuffer =
        BufferFactory.Default.allocate(size.bytes).also {
            it.writeBytes(this)
            it.resetForRead()
        }

    private fun List<ReadBuffer>.bytes(): ByteArray = fold(ByteArray(0)) { all, chunk -> all + chunk.readByteArray(chunk.remaining()) }

    private suspend fun compressed(algorithm: CompressionAlgorithm): ByteArray =
        listOf<ReadBuffer>(compressAsync(plain.toBuffer(), algorithm)).bytes()

    @Test
    fun itsLifeIsThatOfTheOthers() =
        runTest {
            for (algorithm in listOf(CompressionAlgorithm.Gzip, CompressionAlgorithm.Deflate)) {
                val stream = compressed(algorithm)
                val decompressor = BrowserStreamingDecompressor(algorithm, BufferFactory.Default)
                val input = stream.toBuffer()
                assertEquals(emptyList(), decompressor.flush(), "nothing was given")
                decompressor.decompress(input)
                assertEquals(0, input.remaining())
                assertContentEquals(plain, decompressor.finish().bytes(), "$algorithm")
                assertEquals(emptyList(), decompressor.finish(), "the second time")
                assertEquals(emptyList(), decompressor.flush(), "behind the end")
                assertFailsWith<IllegalStateException> { decompressor.decompress(stream.toBuffer()) }

                decompressor.reset()
                decompressor.decompress(stream.copyOf(stream.size - 1).toBuffer())
                assertFailsWith<CompressionException>("$algorithm, cut") { decompressor.finish() }
                assertFailsWith<CompressionException> { decompressor.decompress(stream.toBuffer()) }
                assertFailsWith<CompressionException> { decompressor.finish() }

                decompressor.reset()
                assertFailsWith<CompressionException>("no bytes") { decompressor.finish() }

                decompressor.reset()
                decompressor.decompress(stream.toBuffer())
                assertContentEquals(plain, decompressor.flush().bytes(), "flush is finish")
                assertEquals(emptyList(), decompressor.finish())
                decompressor.close()
                assertFailsWith<IllegalStateException> { decompressor.finish() }
            }
        }

    /** What they are given is the caller's again when the call returns, also where all the work is done in `finish()`. */
    @Test
    fun theInputIsOverwrittenBeforeTheEnd() =
        runTest {
            val algorithm = CompressionAlgorithm.Gzip
            val compressor = BrowserStreamingCompressor(algorithm, BufferFactory.Default)
            overwrittenAfter(plain) { compressor.compress(it) }
            val stream = compressor.finish().bytes()
            compressor.close()
            val decompressor = BrowserStreamingDecompressor(algorithm, BufferFactory.Default)
            overwrittenAfter(stream) { decompressor.decompress(it) }
            assertContentEquals(plain, decompressor.finish().bytes())
            decompressor.close()
        }

    private inline fun overwrittenAfter(
        bytes: ByteArray,
        call: (ReadBuffer) -> Unit,
    ) {
        val lent = BufferFactory.Default.allocate(bytes.size.bytes)
        lent.writeBytes(bytes)
        lent.resetForRead()
        call(lent)
        lent.resetForWrite()
        lent.writeBytes(ByteArray(bytes.size))
    }
}
