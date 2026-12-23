package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.testkit.suspendLeakChecked
import com.ditchoom.buffer.writeBytes
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** The suspending `use { }` helpers and one-shots pass every chunk on, the last ones of `finish()` too, and keep none. */
class SuspendingUseTests {
    /** Gives [chunks] of one byte for each call, numbered through. */
    private class Counting(
        override val bufferFactory: BufferFactory,
        private val chunks: Int,
        private val finishFails: Throwable? = null,
    ) : SuspendingStreamingCompressor,
        SuspendingStreamingDecompressor {
        val calls = mutableListOf<String>()
        private var made = 0

        private fun output(): List<ReadBuffer> =
            List(chunks) {
                bufferFactory.allocate(1.bytes).also {
                    it.writeByte((made++).toByte())
                    it.resetForRead()
                }
            }

        override suspend fun compress(input: ReadBuffer): List<ReadBuffer> = output().also { calls += "compress" }

        override suspend fun decompress(input: ReadBuffer): List<ReadBuffer> = output().also { calls += "decompress" }

        override suspend fun flush(): List<ReadBuffer> = output()

        override suspend fun finish(): List<ReadBuffer> {
            calls += "finish"
            finishFails?.let { throw it }
            return output()
        }

        override fun reset() = Unit

        override fun close() {
            calls += "close"
        }
    }

    private class Received(
        private val refuse: Int = Int.MAX_VALUE,
    ) {
        val failure = IllegalStateException("the consumer failed")
        val bytes = mutableListOf<Byte>()

        val take: suspend (ReadBuffer) -> Unit = {
            yield()
            while (it.hasRemaining()) bytes += it.readByte()
            it.freeIfNeeded()
            if (bytes.size == refuse) throw failure
        }
    }

    private val nothing = ReadBuffer.EMPTY_BUFFER

    @Test
    fun everyChunkGoesThroughOnOutputThoseOfFinishToo() =
        runTest {
            suspendLeakChecked { scope ->
                val compressor = Counting(scope.factory, chunks = 2)
                val compressed = Received()
                val result =
                    (compressor as SuspendingStreamingCompressor).use(compressed.take) { compress ->
                        compress(nothing)
                        compress(nothing)
                        "result"
                    }
                assertEquals("result", result)
                assertEquals(listOf<Byte>(0, 1, 2, 3, 4, 5), compressed.bytes)
                assertEquals(listOf("compress", "compress", "finish", "close"), compressor.calls)

                val decompressor = Counting(scope.factory, chunks = 2)
                val decompressed = Received()
                (decompressor as SuspendingStreamingDecompressor).use(decompressed.take) { decompress -> decompress(nothing) }
                assertEquals(listOf<Byte>(0, 1, 2, 3), decompressed.bytes)
                assertEquals(listOf("decompress", "finish", "close"), decompressor.calls)
            }
        }

    /** The consumer fails at each chunk in turn: the chunks it never saw go back. */
    @Test
    fun aConsumerThatFailsLeavesNoChunkOut() =
        runTest {
            for (refuse in 1..6) {
                suspendLeakChecked { scope ->
                    val compressor = Counting(scope.factory, chunks = 3)
                    val received = Received(refuse)
                    val thrown =
                        assertFailsWith<IllegalStateException> {
                            (compressor as SuspendingStreamingCompressor).use(received.take) { compress -> compress(nothing) }
                        }
                    assertSame(received.failure, thrown)
                    assertEquals(refuse, received.bytes.size)
                    assertEquals("close", compressor.calls.last())
                }
            }
        }

    @Test
    fun aFailedBlockGetsNoEndAndARefusedEndCloses() =
        runTest {
            val failure = IllegalStateException("the source failed")
            val failing = Counting(BufferFactory.Default, chunks = 1)
            val thrown =
                assertFailsWith<IllegalStateException> {
                    (failing as SuspendingStreamingDecompressor).use<Unit>(Received().take) { throw failure }
                }
            assertSame(failure, thrown)
            assertEquals(listOf("close"), failing.calls)

            val refused = CompressionException("cut")
            val cut = Counting(BufferFactory.Default, chunks = 1, finishFails = refused)
            assertSame(refused, assertFailsWith<CompressionException> { (cut as SuspendingStreamingDecompressor).use(Received().take) { } })
            assertEquals(listOf("finish", "close"), cut.calls)
        }

    private fun ByteArray.toBuffer(factory: BufferFactory = BufferFactory.Default): ReadBuffer =
        factory.allocate(size.bytes).also {
            it.writeBytes(this)
            it.resetForRead()
        }

    private fun ReadBuffer.bytesAndFree(): ByteArray = readByteArray(remaining()).also { freeIfNeeded() }

    private val plain = ByteArray(100_000) { (it % 251).toByte() }

    @Test
    fun aRoundTripThroughTheHelpersIsWholeAndLeavesNothingOut() =
        runTest {
            for (algorithm in listOf(CompressionAlgorithm.Gzip, CompressionAlgorithm.Deflate)) {
                suspendLeakChecked { scope ->
                    val compressed = Received()
                    SuspendingStreamingCompressor.create(algorithm, bufferFactory = scope.factory).use(compressed.take) { compress ->
                        compress(plain.toBuffer())
                    }
                    val back = Received()
                    SuspendingStreamingDecompressor.create(algorithm, scope.factory).use(back.take) { decompress ->
                        decompress(compressed.bytes.toByteArray().toBuffer())
                    }
                    assertContentEquals(plain, back.bytes.toByteArray(), "$algorithm")
                }
            }
        }

    /** One buffer comes out of a one-shot, whichever way it was put together, and none when it fails. */
    @Test
    fun aOneShotLeavesOnlyItsResult() =
        runTest {
            suspendLeakChecked { scope ->
                val factory = scope.factory
                val compressed = compressAsync(plain.toBuffer(), CompressionAlgorithm.Gzip, factory = factory).bytesAndFree()
                for (expected in listOf(0, 10, plain.size, 2 * plain.size)) {
                    val whole = decompressAsync(compressed.toBuffer(), CompressionAlgorithm.Gzip, factory, expected.bytes)
                    assertContentEquals(plain, whole.bytesAndFree(), "expecting $expected")
                    assertFailsWith<CompressionException> {
                        decompressAsync(
                            compressed.copyOf(compressed.size - 1).toBuffer(),
                            CompressionAlgorithm.Gzip,
                            factory,
                            expected.bytes,
                        )
                    }
                }
                if (supportsRawDeflate) {
                    val message = compressWithSyncFlush(plain.toBuffer(), factory = factory).bytesAndFree()
                    assertContentEquals(plain, decompressWithSyncFlush(message.toBuffer(), factory).bytesAndFree())
                    assertFailsWith<CompressionException> { decompressWithSyncFlush(message.copyOf(message.size / 2).toBuffer(), factory) }
                }
            }
        }
}
