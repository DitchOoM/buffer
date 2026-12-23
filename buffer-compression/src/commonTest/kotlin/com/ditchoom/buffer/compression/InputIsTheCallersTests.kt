package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.writeBytes
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals

/**
 * What a compressor or decompressor is given is the caller's again when the call returns: each piece here is overwritten and freed at once,
 * and the stream gives out what was in it. So too the dictionary, which a stream uses again after `reset()`.
 */
class InputIsTheCallersTests {
    private val plain = ByteArray(5_000) { (it * 31 % 251).toByte() }

    private val factories: List<BufferFactory> = listOf(BufferFactory.Default, BufferFactory.managed(), BufferPool())

    private inline fun lend(
        factory: BufferFactory,
        bytes: ByteArray,
        call: (ReadBuffer) -> Unit,
    ) {
        val lent: PlatformBuffer = factory.allocate(bytes.size.bytes)
        lent.writeBytes(bytes)
        lent.resetForRead()
        call(lent)
        lent.resetForWrite()
        repeat(bytes.size) { lent.writeByte(0x55) }
        lent.freeNativeMemory()
    }

    private inline fun inPieces(
        factory: BufferFactory,
        bytes: ByteArray,
        call: (ReadBuffer) -> Unit,
    ) {
        for (start in bytes.indices step 700) lend(factory, bytes.copyOfRange(start, minOf(start + 700, bytes.size)), call)
    }

    private class Sink {
        val bytes = mutableListOf<Byte>()

        fun take(chunk: ReadBuffer) {
            while (chunk.hasRemaining()) bytes += chunk.readByte()
            chunk.freeIfNeeded()
        }

        fun take(chunks: List<ReadBuffer>) = chunks.forEach { take(it) }
    }

    private suspend fun zlib(dictionary: ByteArray? = null): ByteArray =
        compressAsync(managed(plain), CompressionAlgorithm.Deflate, dictionary = dictionary?.let(::managed)).let {
            ByteArray(it.remaining()) { _ -> it.readByte() }
        }

    private suspend fun plainOf(
        zlib: ByteArray,
        dictionary: ByteArray? = null,
    ): ByteArray =
        decompressAsync(managed(zlib), CompressionAlgorithm.Deflate, dictionary = dictionary?.let(::managed)).let {
            ByteArray(it.remaining()) { _ -> it.readByte() }
        }

    private fun managed(bytes: ByteArray): ReadBuffer = BufferFactory.managed().wrap(bytes.copyOf())

    @Test
    fun syncCompressor() =
        runTest {
            if (!supportsSyncCompression) return@runTest
            for (factory in factories) {
                val out = Sink()
                val stream = StreamingCompressor.create(CompressionAlgorithm.Deflate)
                stream.use(out::take) { compress -> inPieces(factory, plain, compress) }
                assertContentEquals(plain, plainOf(out.bytes.toByteArray()))
            }
        }

    @Test
    fun syncDecompressor() =
        runTest {
            if (!supportsSyncCompression) return@runTest
            val zlib = zlib()
            for (factory in factories) {
                val out = Sink()
                val stream = StreamingDecompressor.create(CompressionAlgorithm.Deflate)
                stream.use(out::take) { decompress -> inPieces(factory, zlib, decompress) }
                assertContentEquals(plain, out.bytes.toByteArray())
            }
        }

    @Test
    fun suspendingCompressor() =
        runTest {
            for (factory in factories) {
                val out = Sink()
                val compressor = SuspendingStreamingCompressor.create(CompressionAlgorithm.Deflate)
                inPieces(factory, plain) { out.take(compressor.compress(it)) }
                out.take(compressor.finish())
                compressor.close()
                assertContentEquals(plain, plainOf(out.bytes.toByteArray()))
            }
        }

    @Test
    fun suspendingDecompressor() =
        runTest {
            val zlib = zlib()
            for (factory in factories) {
                val out = Sink()
                val decompressor = SuspendingStreamingDecompressor.create(CompressionAlgorithm.Deflate)
                inPieces(factory, zlib) { out.take(decompressor.decompress(it)) }
                out.take(decompressor.finish())
                decompressor.close()
                assertContentEquals(plain, out.bytes.toByteArray())
            }
        }

    @Test
    fun dictionaryOfAStreamThatIsUsedAgain() =
        runTest {
            if (!supportsSyncCompression) return@runTest
            val dictionary = plain.copyOf(1_000)
            val zlib = zlib(dictionary)
            for (factory in factories) {
                lateinit var compressor: StreamingCompressor
                lateinit var decompressor: StreamingDecompressor
                lend(factory, dictionary) { compressor = StreamingCompressor.create(CompressionAlgorithm.Deflate, dictionary = it) }
                lend(factory, dictionary) { decompressor = StreamingDecompressor.create(CompressionAlgorithm.Deflate, dictionary = it) }
                repeat(2) {
                    val compressed = Sink()
                    compressor.compress(managed(plain), compressed::take)
                    compressor.finish(compressed::take)
                    compressor.reset()
                    assertContentEquals(plain, plainOf(compressed.bytes.toByteArray(), dictionary))
                    val out = Sink()
                    decompressor.decompress(managed(zlib), out::take)
                    decompressor.finish(out::take)
                    decompressor.reset()
                    assertContentEquals(plain, out.bytes.toByteArray())
                }
                compressor.close()
                decompressor.close()
            }
        }
}
