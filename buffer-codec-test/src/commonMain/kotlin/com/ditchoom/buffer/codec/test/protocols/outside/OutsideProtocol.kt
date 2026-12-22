package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.annotations.FromOutside
import com.ditchoom.buffer.codec.annotations.ProtocolMessage
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import kotlin.jvm.JvmInline

@JvmInline
value class SensorId(
    val raw: Int,
)

/** `sensor` is not on the wire: the caller of `decode` supplies it. */
@ProtocolMessage
data class Sample(
    @FromOutside val sensor: SensorId,
    val celsius: Float,
    val seconds: Short,
)

/** A message with its own outside value and a nested message that has another: decode asks for both. */
@ProtocolMessage
data class Tagged(
    val id: UShort,
    val sample: Sample,
    @FromOutside val region: UByte,
)

/** The same outside value (same name, same type) in the outer and the nested message is one parameter. */
@ProtocolMessage
data class Shared(
    @FromOutside val sensor: SensorId,
    val sample: Sample,
    val tail: UByte,
)

/** The body is a value another codec owns end to end (JSON, say); it never needs the outside value. */
data class TextBody(
    val text: String,
)

/** Stands in for a codec the user brings (`Json.codec<T>()` reads and writes the whole remaining body). */
object TextBodyCodec : com.ditchoom.buffer.codec.Codec<TextBody> {
    override val wireSize: com.ditchoom.buffer.codec.WireSize =
        com.ditchoom.buffer.codec.WireSize
            .atLeast(0.bytes)

    override fun decode(
        buffer: com.ditchoom.buffer.ReadBuffer,
        context: com.ditchoom.buffer.codec.DecodeContext,
    ): TextBody = TextBody(buffer.readText(buffer.remaining(), Utf8.Strict))

    override fun encode(
        buffer: com.ditchoom.buffer.WriteBuffer,
        value: TextBody,
        context: com.ditchoom.buffer.codec.EncodeContext,
    ) {
        buffer.writeText(value.text, Utf8.Strict)
    }

    override fun wireSize(
        value: TextBody,
        context: com.ditchoom.buffer.codec.EncodeContext,
    ): com.ditchoom.buffer.codec.WireSize =
        com.ditchoom.buffer.codec.WireSize
            .atLeast(0.bytes)
}

/** The outside value sits in the envelope; the body keeps its own codec, so nothing has to pass through it. */
@ProtocolMessage
data class Alert(
    @FromOutside val id: SensorId,
    @com.ditchoom.buffer.codec.annotations.UseCodec(TextBodyCodec::class) val body: TextBody,
)
