package com.ditchoom.buffer.codec.test.protocols.mqtt

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.BoundingLengthCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor

/**
 * Reference user codec for MQTT v3.1.1 §2.2.3
 * Remaining Length encoding (7 data bits + continuation bit per byte,
 * LSB-first, max 4 bytes).
 *
 * Implements [BoundingLengthCodec] so the processor wraps subsequent
 * fields in the outer-limit-capture try/finally pattern,
 * driven by interface inspection rather than the legacy
 * `@RemainingLength` annotation. Produces byte-exact wire output
 * matching the `appendDecodeRemainingLength` /
 * `appendEncodeRemainingLength` emit.
 *
 * Lives with the MQTT fixtures (not in `:buffer-codec`) because it's
 * MQTT-specific. The design doc explicitly rejects a
 * `:buffer-codec-stdlib` of common length codecs as premature
 * bundling — each consumer authors the codec it needs.
 */
object MqttRemainingLengthCodec : BoundingLengthCodec<UInt> {
    override val wireSize: WireSize = WireSize.between(1.bytes, 4.bytes)

    private const val MAX_VALUE: UInt = 0x0FFF_FFFFu

    override val maxWireSize: ByteCount = 4.bytes

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): UInt {
        var value = 0u
        var multiplier = 1u
        repeat(4) {
            val encoded = buffer.readUByte().toUInt()
            value += (encoded and 0x7Fu) * multiplier
            if ((encoded and 0x80u) == 0u) return value
            multiplier *= 128u
        }
        throw DecodeException(
            fieldPath = "MqttRemainingLength",
            bufferPosition = buffer.position(),
            expected = "continuation bit clear within 4 bytes",
            actual = "5th continuation byte (malformed per MQTT v3.1.1 §2.2.3)",
        )
    }

    override fun encode(
        buffer: WriteBuffer,
        value: UInt,
        context: EncodeContext,
    ) {
        require(value <= MAX_VALUE) {
            "MQTT remaining length must be <= $MAX_VALUE; got $value"
        }
        var remaining = value
        do {
            var encodedByte = remaining and 0x7Fu
            remaining = remaining shr 7
            if (remaining > 0u) encodedByte = encodedByte or 0x80u
            buffer.writeByte(encodedByte.toByte())
        } while (remaining > 0u)
    }

    override fun wireSize(
        value: UInt,
        context: EncodeContext,
    ): WireSize =
        WireSize.exact(
            (
                when {
                    value < 128u -> 1
                    value < 16_384u -> 2
                    value < 2_097_152u -> 3
                    else -> 4
                }
            ).bytes,
        )

    override fun peekLength(
        stream: StreamProcessor,
        baseOffset: Int,
    ): FrameSize {
        var value = 0L
        var multiplier = 1L
        for (i in 0 until 4) {
            if (stream.available() - baseOffset <= i) return FrameSize.NeedsMoreData
            val encoded = stream.peekByte(baseOffset + i).toInt() and 0xFF
            value += (encoded and 0x7F) * multiplier
            if (encoded and 0x80 == 0) return FrameSize.declared(i + 1, value)
            multiplier *= 128
        }
        throw DecodeException(
            fieldPath = "MqttRemainingLength",
            bufferPosition = baseOffset + 4,
            expected = "continuation bit clear within 4 bytes",
            actual = "5th continuation byte (malformed per MQTT v3.1.1 §2.2.3)",
        )
    }

    override fun applyBound(
        buffer: ReadBuffer,
        decodedValue: UInt,
    ) {
        buffer.setLimit(buffer.position() + decodedValue.toInt())
    }
}
