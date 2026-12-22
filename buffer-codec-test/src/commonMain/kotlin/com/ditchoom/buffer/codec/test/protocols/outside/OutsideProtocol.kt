package com.ditchoom.buffer.codec.test.protocols.outside

import com.ditchoom.buffer.codec.annotations.FromOutside
import com.ditchoom.buffer.codec.annotations.ProtocolMessage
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
