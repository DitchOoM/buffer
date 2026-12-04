package com.ditchoom.buffer.compression

import com.ditchoom.buffer.toReadBuffer
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * `java.util.zip.Inflater.setDictionary` reports a dictionary whose Adler-32 does not match the
 * stream header as a bare [IllegalArgumentException]. That is bad input, not a caller bug, so it
 * must arrive as the [CompressionException] the Apple and Linux zlib backends raise for the same
 * stream.
 */
class JvmDictionaryMismatchTest {
    @Test
    fun mismatchedDictionaryThrowsCompressionExceptionStreaming() {
        val compressed =
            compress(
                "topic=sensors/livingroom/temperature;value=21.5C".toReadBuffer(),
                CompressionAlgorithm.Deflate,
                dictionary = "topic=sensors/livingroom/temperature;value=".toReadBuffer(),
            )
        assertIs<CompressionResult.Success>(compressed)

        val decompressor =
            StreamingDecompressor.create(
                CompressionAlgorithm.Deflate,
                dictionary = "a dictionary the stream was not compressed with".toReadBuffer(),
            )
        try {
            assertFailsWith<CompressionException> {
                decompressor.decompress(compressed.buffer) {}
                decompressor.finish {}
            }
        } finally {
            decompressor.close()
        }
    }
}
