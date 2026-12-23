@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.writeInto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** An application's own [WriteBuffer] is lent what is written into it for the length of the write, whichever way the bytes were encoded. */
class WriteIntoAnAppsBufferTest {
    private class Keeping(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner {
        val kept = ArrayList<ReadBuffer>()

        override fun write(buffer: ReadBuffer) {
            kept += buffer
            inner.write(buffer)
        }
    }

    /** Its size is between 8 and 512 bytes, so the room of 256 does not decide whether a value fits. */
    private object Longs : Codec<Int> {
        override val wireSize: WireSize = WireSize.between(8.bytes, 512.bytes)

        override fun encode(
            buffer: WriteBuffer,
            value: Int,
            context: EncodeContext,
        ) = repeat(value) { buffer.writeLong(it.toLong()) }

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ): Int = buffer.remaining() / Long.SIZE_BYTES
    }

    private fun destination() = Keeping(BufferFactory.managed().allocate(256.bytes))

    private fun check(
        destination: Keeping,
        what: String,
    ) {
        assertEquals(24, destination.position(), what)
        assertEquals(1, destination.kept.size, what)
        for (bytes in destination.kept) assertFailsWith<IllegalStateException>(what) { bytes[0] }
    }

    @Test
    fun aValueThatMayNotFit() {
        val destination = destination()
        Longs.encodeIfFits(destination, 3)
        check(destination, "encodeIfFits")
    }

    @Test
    fun encodedSegments() {
        val destination = destination()
        val segments = Longs.encodeToSegments(3)
        segments.writeInto(destination)
        segments.close()
        check(destination, "writeInto")
    }
}
