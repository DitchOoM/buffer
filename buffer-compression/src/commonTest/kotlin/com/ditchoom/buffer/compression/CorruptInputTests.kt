package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.readString
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeString
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Corrupt compressed input ends in a typed failure on every platform: [CompressionException] from
 * the streaming decompressors, [CompressionResult.Failure] from one-shot [decompress]. Never a raw
 * platform exception, and never a process abort (Node's zlib asserts when written after an error).
 */
class CorruptInputTests {
    private val factory = BufferFactory.Default

    private class Case(
        val name: String,
        val algorithm: CompressionAlgorithm,
        val bytes: ByteArray,
    )

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private val cases =
        buildList {
            // zlib header, then a block of the reserved type 11 ("invalid block type").
            add(Case("deflate invalid block", CompressionAlgorithm.Deflate, bytes(0x78, 0x9C, 0xFF, 0xFF, 0xFF, 0xFF)))
            // FCHECK fails ("incorrect header check").
            add(Case("deflate bad header", CompressionAlgorithm.Deflate, bytes(0x78, 0x00, 0x01, 0x02, 0x03)))
            // gzip header, then a block of the reserved type.
            add(
                Case(
                    "gzip invalid block",
                    CompressionAlgorithm.Gzip,
                    bytes(0x1F, 0x8B, 0x08, 0, 0, 0, 0, 0, 0, 0x03, 0xFF, 0xFF, 0xFF, 0xFF),
                ),
            )
            if (supportsRawDeflate) {
                add(Case("raw invalid block", CompressionAlgorithm.Raw, bytes(0xFF, 0xFF, 0xFF, 0xFF)))
            }
        }

    private fun Case.input(): ReadBuffer {
        val buffer = factory.allocate(bytes.size.bytes)
        buffer.writeBytes(bytes)
        buffer.resetForRead()
        return buffer
    }

    /** After the failure, [StreamingDecompressor.reset] gives a decompressor that inflates valid input. */
    private fun assertRecoversAfterReset(
        d: StreamingDecompressor,
        case: Case,
    ) {
        val text = "hello after a corrupt frame"
        val valid = compress(factory.allocate(text.length.bytes).apply { writeString(text) }.also { it.resetForRead() }, case.algorithm)
        d.reset()
        val out = StringBuilder()
        d.decompress(valid.getOrThrow()) { out.append(it.readString(it.remaining())) }
        d.finish { out.append(it.readString(it.remaining())) }
        assertEquals(text, out.toString(), "${case.name}: inflates after reset")
    }

    @Test
    fun streamingDecompressorFlushFailsTyped() {
        if (!supportsSyncCompression) return
        for (case in cases) {
            val d = StreamingDecompressor.create(case.algorithm, factory)
            try {
                assertFailsWith<CompressionException>(case.name) {
                    d.decompress(case.input()) { }
                    d.flush { }
                }
                assertRecoversAfterReset(d, case)
            } finally {
                d.close()
            }
        }
    }

    @Test
    fun streamingDecompressorFinishFailsTyped() {
        if (!supportsSyncCompression) return
        for (case in cases) {
            val d = StreamingDecompressor.create(case.algorithm, factory)
            try {
                assertFailsWith<CompressionException>(case.name) {
                    d.decompress(case.input()) { }
                    d.finish { }
                }
                assertRecoversAfterReset(d, case)
            } finally {
                d.close()
            }
        }
    }

    @Test
    fun oneShotDecompressReturnsFailure() {
        if (!supportsSyncCompression) return
        for (case in cases) {
            assertIs<CompressionResult.Failure>(decompress(case.input(), case.algorithm), case.name)
        }
    }

    @Test
    fun suspendingDecompressorFailsTyped() =
        runTest {
            for (case in cases) {
                val d = SuspendingStreamingDecompressor.create(case.algorithm, factory)
                try {
                    assertFailsWith<CompressionException>(case.name) {
                        d.decompress(case.input())
                        d.finish()
                    }
                } finally {
                    d.close()
                }
            }
        }
}
