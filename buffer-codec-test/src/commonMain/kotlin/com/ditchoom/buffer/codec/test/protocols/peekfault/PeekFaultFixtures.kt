package com.ditchoom.buffer.codec.test.protocols.peekfault

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.BoundingLengthCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.annotations.FramedBy
import com.ditchoom.buffer.codec.annotations.ProtocolMessage

/**
 * A length codec with a bug of its own: after one byte it indexes past an array. A generated peek
 * must let that escape. Reporting it as "needs more data" parks the streaming loop forever on bytes
 * that are already there.
 */
object FaultyLengthCodec : BoundingLengthCodec<UInt> {
    override val maxWireSize: Int = 1

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): UInt {
        buffer.readByte()
        throw IndexOutOfBoundsException("codec bug: index 2 out of bounds for length 2")
    }

    override fun encode(
        buffer: WriteBuffer,
        value: UInt,
        context: EncodeContext,
    ) {
        buffer.writeByte(value.toByte())
    }

    override fun wireSize(
        value: UInt,
        context: EncodeContext,
    ): WireSize = WireSize.Exact(1)

    override fun applyBound(
        buffer: ReadBuffer,
        decodedValue: UInt,
    ) {
        buffer.setLimit(buffer.position() + decodedValue.toInt())
    }
}

/** A two-byte big-endian length: one byte on hand is a real underflow, so the peek needs more data. */
object TwoByteLengthCodec : BoundingLengthCodec<UInt> {
    override val maxWireSize: Int = 2

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): UInt = buffer.readUnsignedShort().toUInt()

    override fun encode(
        buffer: WriteBuffer,
        value: UInt,
        context: EncodeContext,
    ) {
        buffer.writeUShort(value.toUShort())
    }

    override fun wireSize(
        value: UInt,
        context: EncodeContext,
    ): WireSize = WireSize.Exact(2)

    override fun applyBound(
        buffer: ReadBuffer,
        decodedValue: UInt,
    ) {
        buffer.setLimit(buffer.position() + decodedValue.toInt())
    }
}

@ProtocolMessage
@FramedBy(FaultyLengthCodec::class)
data class FaultyFramed(
    val value: UByte,
)

@ProtocolMessage
@FramedBy(TwoByteLengthCodec::class)
data class TwoByteFramed(
    val value: UByte,
)
