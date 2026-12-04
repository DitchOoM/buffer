package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer

/**
 * Raw bytes as a value: encodes a [ReadBuffer]'s remaining bytes, `[position, limit)`, as they are.
 *
 * States [WireSize.Exact] of `remaining()` and copies with the absolute
 * [WriteBuffer.write]`(source, sourceOffset, length)`, so the source's position and limit never move:
 * the same buffer can be sized, encoded again on a retry, or sent to several destinations, and a
 * buffer shared with another thread is only read. The source must not overlap the destination.
 */
public object Bytes : Encoder<ReadBuffer> {
    override fun encode(
        buffer: WriteBuffer,
        value: ReadBuffer,
        context: EncodeContext,
    ) {
        buffer.write(value, value.position(), value.remaining())
    }

    override fun wireSize(
        value: ReadBuffer,
        context: EncodeContext,
    ): WireSize = WireSize.Exact(value.remaining())
}
