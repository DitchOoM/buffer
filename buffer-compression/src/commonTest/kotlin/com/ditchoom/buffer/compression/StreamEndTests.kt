package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.writeBytes
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

/**
 * An end is reported only when it was seen. One table of streams, cut at every byte and read by every reader this platform has: a cut
 * stream is a [CompressionException], a whole one is its plain bytes.
 */
class StreamEndTests {
    private val factory = BufferFactory.Default

    /** [bytes] as a stream of [algorithm]; it may end at each key of [ends], and is then the plain bytes of the value. */
    private class Stream(
        val name: String,
        val algorithm: CompressionAlgorithm,
        val bytes: ByteArray,
        val ends: Map<Int, ByteArray>,
    )

    private class Reader(
        val name: String,
        val read: suspend (CompressionAlgorithm, ByteArray) -> ByteArray,
    )

    private fun ByteArray.toBuffer(): ReadBuffer =
        factory.allocate(size.bytes).also {
            if (isNotEmpty()) it.writeBytes(this)
            it.resetForRead()
        }

    private class Plain {
        private val parts = mutableListOf<ByteArray>()

        fun take(chunk: ReadBuffer) {
            parts += chunk.readByteArray(chunk.remaining())
            chunk.freeIfNeeded()
        }

        fun bytes() = parts.fold(ByteArray(0)) { all, part -> all + part }
    }

    private fun streamed(
        algorithm: CompressionAlgorithm,
        stream: ByteArray,
        step: Int,
        output: ByteCount,
    ): ByteArray {
        val plain = Plain()
        val decompressor = StreamingDecompressor.create(algorithm, factory, outputBufferSize = output)
        try {
            for (part in stream.asList().chunked(step)) {
                val input = part.toByteArray().toBuffer()
                decompressor.decompress(input, plain::take)
                assertEquals(0, input.remaining(), "$algorithm: input is read, also behind the end")
            }
            decompressor.finish(plain::take)
        } finally {
            decompressor.close()
        }
        return plain.bytes()
    }

    private suspend fun suspended(
        algorithm: CompressionAlgorithm,
        stream: ByteArray,
        step: Int,
        flushing: Boolean,
    ): ByteArray {
        val plain = Plain()
        val decompressor = SuspendingStreamingDecompressor.create(algorithm, factory)
        try {
            for (part in stream.asList().chunked(step)) {
                val input = part.toByteArray().toBuffer()
                decompressor.decompress(input).forEach(plain::take)
                assertEquals(0, input.remaining(), "$algorithm: input is read, also behind the end")
                if (flushing) decompressor.flush().forEach(plain::take)
            }
            decompressor.finish().forEach(plain::take)
        } finally {
            decompressor.close()
        }
        return plain.bytes()
    }

    private val readers =
        buildList {
            add(Reader("suspending") { algorithm, stream -> suspended(algorithm, stream, WHOLE, flushing = false) })
            add(Reader("suspending, a byte at a time") { algorithm, stream -> suspended(algorithm, stream, 1, flushing = false) })
            add(
                Reader("decompressAsync") { algorithm, stream ->
                    decompressAsync(stream.toBuffer(), algorithm).let { it.readByteArray(it.remaining()) }
                },
            )
            if (supportsSyncCompression) {
                add(Reader("suspending, flushed at every byte") { algorithm, stream -> suspended(algorithm, stream, 1, flushing = true) })
                add(Reader("streaming") { algorithm, stream -> streamed(algorithm, stream, WHOLE, OUTPUT) })
                add(Reader("streaming, a byte at a time") { algorithm, stream -> streamed(algorithm, stream, 1, OUTPUT) })
                add(Reader("streaming into single bytes") { algorithm, stream -> streamed(algorithm, stream, WHOLE, 1.bytes) })
                add(
                    Reader("one-shot") { algorithm, stream ->
                        decompress(stream.toBuffer(), algorithm).getOrThrow().let { it.readByteArray(it.remaining()) }
                    },
                )
            }
        }

    private val algorithms =
        buildList {
            add(CompressionAlgorithm.Gzip)
            add(CompressionAlgorithm.Deflate)
            if (supportsRawDeflate) add(CompressionAlgorithm.Raw)
        }

    /**
     * Four letters in no order: a block with its own Huffman codes, in few bytes. The table reads every cut of a stream a byte at a time, so its
     * work grows with the square of the stream's length.
     */
    private val mixed =
        generateSequence(7) { it * 1103515245 + 12345 }
            .take(160)
            .map { ('a'.code + ((it ushr 16) and 3)).toByte() }
            .toList()
            .toByteArray()
    private val plainShort = "Hello, world".encodeToByteArray()
    private val payloads = mapOf("empty" to ByteArray(0), "short" to plainShort, "mixed" to mixed)

    private suspend fun compressed(
        algorithm: CompressionAlgorithm,
        plain: ByteArray,
        level: CompressionLevel = CompressionLevel.Default,
    ): ByteArray = compressAsync(plain.toBuffer(), algorithm, level).let { it.readByteArray(it.remaining()) }

    private suspend fun oneOfEach(of: List<CompressionAlgorithm> = algorithms): List<Stream> =
        of.flatMap { algorithm ->
            payloads.map { (name, plain) ->
                val stream = compressed(algorithm, plain)
                Stream("$algorithm $name", algorithm, stream, mapOf(stream.size to plain))
            } +
                compressed(algorithm, plainShort, CompressionLevel.NoCompression).let {
                    Stream("$algorithm stored", algorithm, it, mapOf(it.size to plainShort))
                }
        }

    /** A gzip member with every optional header field: extra, name, comment and the header's own check. */
    private suspend fun gzipWithEveryHeaderField(): Stream {
        val plain = "fields".encodeToByteArray()
        val bare = compressed(CompressionAlgorithm.Gzip, plain)
        val header =
            byteArrayOf(0x1F, 0x8B.toByte(), 8, 0x1E, 0, 0, 0, 0, 0, 3) +
                byteArrayOf(3, 0, 1, 2, 0) + "name".encodeToByteArray() + 0 + "a comment".encodeToByteArray() + 0
        val check = crc32(header)
        val stream = header + byteArrayOf(check.toByte(), (check shr 8).toByte()) + bare.copyOfRange(10, bare.size)
        return Stream("gzip with every header field", CompressionAlgorithm.Gzip, stream, mapOf(stream.size to plain))
    }

    private fun crc32(bytes: ByteArray): Int {
        var crc = -1
        for (byte in bytes) {
            crc = crc xor (byte.toInt() and 0xFF)
            repeat(8) { crc = (crc ushr 1) xor (if (crc and 1 != 0) 0xEDB88320.toInt() else 0) }
        }
        return crc.inv()
    }

    /** Every reader's answer to every cut of [stream]; the message lists each cut that was answered wrongly. */
    private suspend fun assertEndsOnlyWhereItDoes(stream: Stream) {
        val wrong = mutableListOf<String>()
        for (reader in readers) {
            for (cut in 0..stream.bytes.size) {
                val plain = stream.ends[cut]
                val answer =
                    try {
                        reader.read(stream.algorithm, stream.bytes.copyOf(cut))
                    } catch (_: CompressionException) {
                        null
                    }
                if (!plain.contentEquals(answer)) {
                    val said = if (answer == null) "refused" else "${answer.size} bytes"
                    wrong += "${reader.name}: cut at $cut of ${stream.bytes.size}: $said"
                }
            }
        }
        assertEquals(emptyList(), wrong.take(SHOWN), "${stream.name}: ${wrong.size} wrong")
    }

    private suspend fun assertRefused(
        name: String,
        algorithm: CompressionAlgorithm,
        stream: ByteArray,
    ) {
        for (reader in readers) {
            assertFailsWith<CompressionException>("$name, ${reader.name}") { reader.read(algorithm, stream) }
        }
    }

    /** The table has a stream of each block type: stored, with the fixed codes and with its own. */
    @Test
    fun theTableHasEveryBlockType() =
        runTest {
            if (!supportsSyncCompression) return@runTest // a browser has one level and picks the type itself
            val types =
                oneOfEach().filter { it.algorithm == CompressionAlgorithm.Raw }.associate { it.name to ((it.bytes[0].toInt() shr 1) and 3) }
            assertEquals(mapOf("Raw empty" to 1, "Raw short" to 1, "Raw mixed" to 2, "Raw stored" to 0), types)
        }

    // A test for each format, not one for all: the whole table took 8 s on a slow machine's Node, and Mocha has a deadline for a test.

    @Test
    fun aGzipStreamCutAtAnyByteIsRefused() = everyCutIsRefused(CompressionAlgorithm.Gzip)

    @Test
    fun aDeflateStreamCutAtAnyByteIsRefused() = everyCutIsRefused(CompressionAlgorithm.Deflate)

    @Test
    fun aRawStreamCutAtAnyByteIsRefused() = everyCutIsRefused(CompressionAlgorithm.Raw)

    @Test
    fun aGzipHeaderCutAtAnyByteIsRefused() = runTest { assertEndsOnlyWhereItDoes(gzipWithEveryHeaderField()) }

    private fun everyCutIsRefused(algorithm: CompressionAlgorithm) =
        runTest {
            for (stream in oneOfEach(algorithms.filter { it == algorithm })) assertEndsOnlyWhereItDoes(stream)
        }

    @Test
    fun aWrongChecksumOrLengthIsRefused() =
        runTest {
            for (stream in oneOfEach()) {
                val trailer =
                    when (stream.algorithm) {
                        CompressionAlgorithm.Gzip -> 8
                        CompressionAlgorithm.Deflate -> 4
                        CompressionAlgorithm.Raw -> 0
                    }
                for (at in stream.bytes.size - trailer until stream.bytes.size) {
                    val changed = stream.bytes.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                    assertRefused("${stream.name}, trailer byte $at changed", stream.algorithm, changed)
                }
            }
        }

    @Test
    fun aWrongHeaderCheckIsRefused() =
        runTest {
            val stream = gzipWithEveryHeaderField()
            val nameAt = 15
            val changed = stream.bytes.copyOf().also { it[nameAt] = 'N'.code.toByte() }
            assertRefused("gzip header changed", stream.algorithm, changed)
        }

    @Test
    fun bytesAfterTheEndAreRefused() =
        runTest {
            for (stream in oneOfEach()) {
                // Zeros too, which gzip(1) takes as padding: 502 of them fill a block of a tape.
                for (extra in listOf(
                    byteArrayOf(0x2A),
                    byteArrayOf(0, 0),
                    byteArrayOf(0x2A, 0, 0, -1, -1, 0),
                    ByteArray(9),
                    ByteArray(502),
                )) {
                    assertRefused("${stream.name} and ${extra.size} more", stream.algorithm, stream.bytes + extra)
                }
            }
        }

    /** RFC 1952 section 2.2: members simply follow one another. The browser's DecompressionStream reads one member only. */
    @Test
    fun gzipMembersAreReadToTheLast() =
        runTest {
            val first = compressed(CompressionAlgorithm.Gzip, "one ".encodeToByteArray())
            val both = first + gzipWithEveryHeaderField().bytes
            if (supportsSyncCompression) {
                val ends = mapOf(first.size to "one ".encodeToByteArray(), both.size to "one fields".encodeToByteArray())
                assertEndsOnlyWhereItDoes(Stream("two members", CompressionAlgorithm.Gzip, both, ends))
            } else {
                assertRefused("two members", CompressionAlgorithm.Gzip, both)
            }
        }

    /**
     * Raw deflate also ends where its writer flushed, with the marker 00 00 FF FF or, as permessage-deflate sends it, without it
     * (RFC 7692 section 7.2.1). It ends nowhere else.
     */
    @Test
    fun rawDeflateEndsWhereItsWriterFlushed() =
        runTest {
            if (!supportsRawDeflate) return@runTest
            var stream = ByteArray(0)
            var plain = ByteArray(0)
            val ends = mutableMapOf<Int, ByteArray>()
            val compressor = StreamingCompressor.create(CompressionAlgorithm.Raw)
            try {
                for (message in listOf("Hello".encodeToByteArray(), mixed, "Hello again".encodeToByteArray())) {
                    val part = Plain()
                    compressor.compress(message.toBuffer(), part::take)
                    compressor.flush(part::take)
                    stream += part.bytes()
                    plain += message
                    ends[stream.size - DeflateFormat.SYNC_FLUSH_MARKER_BYTES] = plain
                    ends[stream.size] = plain
                }
                val rest = Plain()
                compressor.finish(rest::take)
                stream += rest.bytes()
                ends[stream.size] = plain
            } finally {
                compressor.close()
            }
            assertEndsOnlyWhereItDoes(Stream("raw, flushed three times", CompressionAlgorithm.Raw, stream, ends))
        }

    /** A message that ends in a final block may still have the flush block behind it (RFC 7692 section 7.2.3.4). */
    @Test
    fun rawDeflateMayHaveAFlushBlockBehindItsFinalBlock() =
        runTest {
            if (!supportsRawDeflate) return@runTest
            val plain = "Hello".encodeToByteArray()
            val stream = compressed(CompressionAlgorithm.Raw, plain)
            for (behind in listOf(byteArrayOf(0), byteArrayOf(0, 0, -1, -1), byteArrayOf(0, 0, 0, -1, -1))) {
                for (reader in readers) {
                    val answer = reader.read(CompressionAlgorithm.Raw, stream + behind)
                    assertContentEquals(plain, answer, "${behind.size} behind, ${reader.name}")
                }
            }
            val message = decompressWithSyncFlush((stream + 0).toBuffer())
            assertContentEquals(plain, message.readByteArray(message.remaining()))
        }

    /** But for the cut before its first byte: a message of no bytes is an empty one. */
    @Test
    fun aMessageCutAtAnyByteIsRefusedWithItsMarker() =
        runTest {
            if (!supportsRawDeflate) return@runTest
            val message = compressWithSyncFlush(mixed.toBuffer()).let { it.readByteArray(it.remaining()) }
            val accepted =
                (1 until message.size).filter { cut ->
                    try {
                        decompressWithSyncFlush(message.copyOf(cut).toBuffer())
                        true
                    } catch (_: CompressionException) {
                        false
                    }
                }
            assertEquals(emptyList(), accepted)
            val whole = decompressWithSyncFlush(message.toBuffer())
            assertContentEquals(mixed, whole.readByteArray(whole.remaining()))
        }

    @Test
    fun aCutStreamLeavesNothingBehindAfterReset() {
        if (!supportsSyncCompression) return
        for (algorithm in algorithms) {
            val stream = compress(mixed.toBuffer(), algorithm).getOrThrow().let { it.readByteArray(it.remaining()) }
            val decompressor = StreamingDecompressor.create(algorithm, factory)
            try {
                for (cut in stream.indices) {
                    decompressor.decompress(stream.copyOf(cut).toBuffer()) { it.freeIfNeeded() }
                    assertFailsWith<CompressionException>("$algorithm cut at $cut") { decompressor.finish { it.freeIfNeeded() } }
                    decompressor.reset()
                }
                val plain = Plain()
                decompressor.decompress(stream.toBuffer(), plain::take)
                decompressor.finish(plain::take)
                assertContentEquals(mixed, plain.bytes(), "$algorithm")
            } finally {
                decompressor.close()
            }
        }
    }

    private class Recording(
        private val finishFails: Throwable,
    ) : StreamingCompressor,
        StreamingDecompressor {
        val calls = mutableListOf<String>()
        override val bufferFactory: BufferFactory get() = BufferFactory.Default

        override fun compress(
            input: ReadBuffer,
            onOutput: (ReadBuffer) -> Unit,
        ) = Unit

        override fun decompress(
            input: ReadBuffer,
            onOutput: (ReadBuffer) -> Unit,
        ) = Unit

        override fun flush(onOutput: (ReadBuffer) -> Unit) = Unit

        override fun finish(onOutput: (ReadBuffer) -> Unit) {
            calls += "finish"
            throw finishFails
        }

        override fun reset() = Unit

        override fun close() {
            calls += "close"
        }
    }

    @Test
    fun useClosesWhenTheEndIsRefused() {
        val refused = CompressionException("cut")
        val recording = Recording(refused)
        assertSame(refused, assertFailsWith<CompressionException> { (recording as StreamingDecompressor).use({ }) { } })
        assertEquals(listOf("finish", "close"), recording.calls)
    }

    /** What failed halfway has no end: a compressor writes none, and the block's own exception is the one that is seen. */
    @Test
    fun useWritesNoEndAfterAFailedBlock() {
        val failure = IllegalStateException("the source failed")
        val uses =
            listOf<(Recording) -> Unit>(
                { (it as StreamingCompressor).use<Unit>({ }) { throw failure } },
                { (it as StreamingDecompressor).use<Unit>({ }) { throw failure } },
            )
        for (use in uses) {
            val recording = Recording(CompressionException("cut"))
            assertSame(failure, assertFailsWith<IllegalStateException> { use(recording) })
            assertEquals(listOf("close"), recording.calls)
        }
    }

    private companion object {
        const val WHOLE = Int.MAX_VALUE
        const val SHOWN = 12
        val OUTPUT = 64.bytes
    }
}
