package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.withPool
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.append
import com.ditchoom.buffer.stream.builder
import com.ditchoom.buffer.testkit.suspendLeakChecked
import com.ditchoom.buffer.writeBytes
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/** What a decompressor and a decompressing stream do once something was thrown: nothing more until reset, and nothing stays out. */
@OptIn(InternalBufferApi::class)
class StreamFailureTests {
    /** The calls that both kinds of decompressor have. */
    private class Calls(
        val name: String,
        val decompress: suspend (ReadBuffer) -> ByteArray,
        val flush: suspend () -> ByteArray,
        val finish: suspend () -> ByteArray,
        val reset: () -> Unit,
        val close: () -> Unit,
    )

    private fun ByteArray.toBuffer(factory: BufferFactory = BufferFactory.Default): ReadBuffer =
        factory.allocate(size.bytes).also {
            it.writeBytes(this)
            it.resetForRead()
        }

    private fun List<ReadBuffer>.take(): ByteArray =
        fold(ByteArray(0)) { all, chunk ->
            val part = chunk.readByteArray(chunk.remaining())
            chunk.freeIfNeeded()
            all + part
        }

    private fun gathered(call: ((ReadBuffer) -> Unit) -> Unit): ByteArray = collectingOutput(call).take()

    private fun suspending(
        algorithm: CompressionAlgorithm,
        factory: BufferFactory,
    ): Calls =
        SuspendingStreamingDecompressor.create(algorithm, factory).let {
            Calls(
                "suspending",
                { input -> it.decompress(input).take() },
                { it.flush().take() },
                { it.finish().take() },
                it::reset,
                it::close,
            )
        }

    private fun synchronous(
        algorithm: CompressionAlgorithm,
        factory: BufferFactory,
    ): Calls =
        StreamingDecompressor.create(algorithm, factory, outputBufferSize = 64.bytes).let {
            Calls(
                "synchronous",
                { input -> gathered { take -> it.decompress(input, take) } },
                { gathered(it::flush) },
                { gathered(it::finish) },
                it::reset,
                it::close,
            )
        }

    private fun each(
        algorithm: CompressionAlgorithm,
        factory: BufferFactory,
    ): List<Calls> =
        buildList {
            add(suspending(algorithm, factory))
            if (supportsSyncCompression) add(synchronous(algorithm, factory))
        }

    private val algorithms =
        buildList {
            add(CompressionAlgorithm.Gzip)
            add(CompressionAlgorithm.Deflate)
            if (supportsRawDeflate) add(CompressionAlgorithm.Raw)
        }

    private val plain = ByteArray(200) { (it % 11).toByte() }

    private suspend fun stored(algorithm: CompressionAlgorithm): ByteArray =
        listOf<ReadBuffer>(compressAsync(plain.toBuffer(), algorithm, CompressionLevel.NoCompression)).take()

    private suspend fun assertTakesNothing(
        calls: Calls,
        input: ByteArray,
        what: String,
    ) {
        assertFailsWith<CompressionException>("$what: decompress") { calls.decompress(input.toBuffer()) }
        assertFailsWith<CompressionException>("$what: flush") { calls.flush() }
        assertFailsWith<CompressionException>("$what: finish") { calls.finish() }
    }

    /** The question for the end has gone into the inflater, so the stream does not go on behind it. */
    @Test
    fun afterARefusedEndNothingIsTakenUntilReset() =
        runTest {
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                val cut = stream.size / 2
                suspendLeakChecked { scope ->
                    for (calls in each(algorithm, scope.factory)) {
                        val what = "$algorithm, ${calls.name}"
                        calls.decompress(stream.copyOf(cut).toBuffer())
                        assertFailsWith<CompressionException>(what) { calls.finish() }
                        assertTakesNothing(calls, stream.copyOfRange(cut, stream.size), what)
                        calls.reset()
                        assertContentEquals(plain, calls.decompress(stream.toBuffer()) + calls.finish(), what)
                        calls.close()
                    }
                }
            }
        }

    @Test
    fun afterRefusedDataNothingIsTakenUntilReset() =
        runTest {
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                suspendLeakChecked { scope ->
                    for (calls in each(algorithm, scope.factory)) {
                        val what = "$algorithm, ${calls.name}"
                        assertFailsWith<CompressionException>(what) {
                            // A block of the type that does not exist, or no header.
                            calls.decompress(ByteArray(40) { -1 }.toBuffer())
                            calls.finish()
                        }
                        assertTakesNothing(calls, stream, what)
                        calls.reset()
                        assertContentEquals(plain, calls.decompress(stream.toBuffer()) + calls.finish(), what)
                        calls.close()
                    }
                }
            }
        }

    /** A callback that throws leaves the input half read. */
    @Test
    fun afterACallbackThatThrewNothingIsTakenUntilReset() =
        runTest {
            if (!supportsSyncCompression) return@runTest
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                val decompressor = StreamingDecompressor.create(algorithm, outputBufferSize = 64.bytes)
                val failure = IllegalStateException("the caller failed")
                val failing: (ReadBuffer) -> Unit = {
                    it.freeIfNeeded()
                    throw failure
                }
                val thrown =
                    assertFailsWith<IllegalStateException> {
                        decompressor.decompress(stream.toBuffer(), failing)
                        decompressor.flush(failing)
                    }
                assertSame(failure, thrown)
                assertFailsWith<CompressionException>("$algorithm") { decompressor.decompress(stream.toBuffer()) { it.freeIfNeeded() } }
                decompressor.reset()
                val again =
                    gathered { take ->
                        decompressor.decompress(stream.toBuffer(), take)
                        decompressor.finish(take)
                    }
                assertContentEquals(plain, again, "$algorithm")
                decompressor.close()
            }
        }

    /** `while (input.hasRemaining()) decompress(input)` ends, also with bytes behind the end, which `finish()` refuses. */
    @Test
    fun allInputIsReadAlsoBehindTheEnd() =
        runTest {
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                for (calls in each(algorithm, BufferFactory.Default)) {
                    val input = (stream + ByteArray(9) { 0x2A }).toBuffer()
                    // Gzip looks for a further member here, and Node and the browser look at the bytes only at the end.
                    val refusedAtOnce = assertReadOrRefused { calls.decompress(input) }
                    if (!refusedAtOnce) {
                        assertEquals(0, input.remaining(), "$algorithm, ${calls.name}")
                        val more = byteArrayOf(1, 2).toBuffer()
                        calls.decompress(more)
                        assertEquals(0, more.remaining(), "$algorithm, ${calls.name}: behind the end")
                    }
                    assertFailsWith<CompressionException>("$algorithm, ${calls.name}") { calls.finish() }
                    calls.close()
                }
            }
        }

    private suspend fun assertReadOrRefused(call: suspend () -> Unit): Boolean =
        try {
            call()
            false
        } catch (_: CompressionException) {
            true
        }

    private interface Stream {
        suspend fun append(chunk: ReadBuffer)

        suspend fun finish()

        fun release()
    }

    private fun suspendingStream(
        pool: BufferPool,
        algorithm: CompressionAlgorithm,
    ): Stream {
        val processor = StreamProcessor.builder(pool).decompress(algorithm).buildSuspending()
        return object : Stream {
            override suspend fun append(chunk: ReadBuffer) = processor.append(chunk)

            override suspend fun finish() = processor.finish()

            override fun release() = processor.release()
        }
    }

    private fun synchronousStream(
        pool: BufferPool,
        algorithm: CompressionAlgorithm,
    ): Stream {
        val processor = StreamProcessor.builder(pool).decompress(algorithm).build()
        return object : Stream {
            override suspend fun append(chunk: ReadBuffer) = processor.append(chunk)

            override suspend fun finish() = processor.finish()

            override fun release() = processor.release()
        }
    }

    private val streams: List<(BufferPool, CompressionAlgorithm) -> Stream> =
        buildList {
            add(::suspendingStream)
            if (supportsSyncCompression) add(::synchronousStream)
        }

    /** What cleans up in a `finally` must not hide why. */
    @Test
    fun releaseOfACutStreamKeepsTheFirstException() =
        runTest {
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                for (first in listOf(IllegalStateException("the source failed"), CancellationException("the caller left"))) {
                    for (open in streams) {
                        val thrown =
                            assertFailsWith<IllegalStateException>("$algorithm") {
                                suspendLeakChecked { scope ->
                                    withPool(factory = scope.factory) { pool ->
                                        val processor = open(pool, algorithm)
                                        try {
                                            processor.append(stream.copyOf(stream.size / 2).toBuffer(pool))
                                            throw first
                                        } finally {
                                            processor.release()
                                        }
                                    }
                                }
                            }
                        assertSame<Throwable>(first, thrown, "$algorithm")
                        assertEquals(emptyList(), thrown.suppressedExceptions, "$algorithm: nothing stays out")
                    }
                }
            }
        }

    @Test
    fun aStreamWhoseEndWasRefusedTakesNoMoreAndReleasesEverything() =
        runTest {
            for (algorithm in algorithms) {
                val stream = stored(algorithm)
                val cut = stream.size / 2
                for (open in streams) {
                    suspendLeakChecked { scope ->
                        withPool(factory = scope.factory) { pool ->
                            val processor = open(pool, algorithm)
                            processor.append(stream.copyOf(cut).toBuffer(pool))
                            assertFailsWith<CompressionException>("$algorithm") { processor.finish() }
                            assertFailsWith<CompressionException>("$algorithm") {
                                processor.append(stream.copyOfRange(cut, stream.size).toBuffer(pool))
                            }
                            assertFailsWith<CompressionException>("$algorithm") { processor.finish() }
                            processor.release()
                        }
                    }
                }
            }
        }
}
