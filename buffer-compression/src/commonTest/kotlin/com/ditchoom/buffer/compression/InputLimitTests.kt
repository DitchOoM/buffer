package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import kotlin.test.Test
import kotlin.test.assertEquals

/** What is compressed starts at the position and ends at the limit, with other bytes of the same memory on both sides. */
class InputLimitTests {
    @Test
    fun onlyTheBytesUpToTheLimitAreCompressed() {
        if (!supportsSyncCompression) return
        val factories =
            listOf(
                "default" to BufferFactory.Default,
                "managed" to BufferFactory.managed(),
                "pool" to BufferPool(maxPoolSize = 1, defaultBufferSize = 256.bytes),
            )
        for ((kind, factory) in factories) {
            for (algorithm in listOf(CompressionAlgorithm.Deflate, CompressionAlgorithm.Raw, CompressionAlgorithm.Gzip)) {
                val chunk = factory.allocate(256.bytes)
                repeat(256) { chunk.writeByte(if (it in 8 until 48) it.toByte() else 0x5E) }
                chunk.position(0)
                chunk.setLimit(48)
                chunk.position(8)
                val plain = decompress(compress(chunk, algorithm).getOrThrow(), algorithm).getOrThrow()
                assertEquals(List(40) { (8 + it).toByte() }, List(plain.remaining()) { plain.readByte() }, "$kind, $algorithm")
                assertEquals(48, chunk.position(), "$kind, $algorithm")
            }
        }
    }
}
