package com.ditchoom.buffer.codec.test.protocols.packed

import com.ditchoom.buffer.codec.annotations.Endianness
import com.ditchoom.buffer.codec.annotations.Packed
import com.ditchoom.buffer.codec.annotations.ProtocolMessage
import com.ditchoom.buffer.codec.annotations.WireOrder
import kotlin.jvm.JvmInline

/**
 * `@Packed` fixtures. Each packed class has a `data class` twin with the same fields in the same
 * order; the wire bytes of the two must be equal (see PackedWireParityTest).
 */
@Packed
@JvmInline
value class Reading internal constructor(
    val bits: Long,
) {
    val celsius: Float get() = unpackCelsius()
    val seconds: Short get() = unpackSeconds()
    val sensor: Short get() = unpackSensor()
}

@ProtocolMessage
data class ReadingTwin(
    val celsius: Float,
    val seconds: Short,
    val sensor: Short,
)

/** One of each width, 1 + 1 + 2 + 4 = 8 bytes, filling a Long. */
@Packed
@JvmInline
value class Mixed internal constructor(
    val bits: Long,
) {
    val on: Boolean get() = unpackOn()
    val small: Byte get() = unpackSmall()
    val ushort: UShort get() = unpackUshort()
    val count: UInt get() = unpackCount()
}

@ProtocolMessage
data class MixedTwin(
    val on: Boolean,
    val small: Byte,
    val ushort: UShort,
    val count: UInt,
)

/** Three bytes in an `Int`: the spare high byte is zero and not on the wire. */
@Packed
@JvmInline
value class Rgb internal constructor(
    val bits: Int,
) {
    val r: UByte get() = unpackR()
    val g: UByte get() = unpackG()
    val b: UByte get() = unpackB()
}

@ProtocolMessage
data class RgbTwin(
    val r: UByte,
    val g: UByte,
    val b: UByte,
)

/** An unsigned storage type. */
@Packed
@JvmInline
value class Tag internal constructor(
    val bits: UInt,
) {
    val kind: UByte get() = unpackKind()
    val id: UShort get() = unpackId()
}

@ProtocolMessage
data class TagTwin(
    val kind: UByte,
    val id: UShort,
)

@Packed
@JvmInline
value class Wide internal constructor(
    val bits: ULong,
) {
    val a: Int get() = unpackA()
    val b: Short get() = unpackB()
    val c: Byte get() = unpackC()
}

@ProtocolMessage
data class WideTwin(
    val a: Int,
    val b: Short,
    val c: Byte,
)

/** Little-endian for the whole class. */
@Packed(wireOrder = Endianness.Little)
@JvmInline
value class LittleReading internal constructor(
    val bits: Long,
) {
    val celsius: Float get() = unpackCelsius()
    val seconds: Short get() = unpackSeconds()
    val sensor: Short get() = unpackSensor()
}

@ProtocolMessage(wireOrder = Endianness.Little)
data class LittleReadingTwin(
    val celsius: Float,
    val seconds: Short,
    val sensor: Short,
)

/** A different order on one part. */
@Packed(wireOrder = Endianness.Big)
@JvmInline
value class MixedOrder internal constructor(
    val bits: Long,
) {
    val id: Int get() = unpackId()

    @WireOrder(Endianness.Little)
    val seconds: Short get() = unpackSeconds()
    val flag: Boolean get() = unpackFlag()
}

@ProtocolMessage(wireOrder = Endianness.Big)
data class MixedOrderTwin(
    val id: Int,
    @WireOrder(Endianness.Little) val seconds: Short,
    val flag: Boolean,
)

/** A part that is a value class over a supported type. */
@JvmInline
value class Celsius(
    val degrees: Float,
)

@Packed
@JvmInline
value class Wrapped internal constructor(
    val bits: Long,
) {
    val temperature: Celsius get() = unpackTemperature()
    val sensor: Short get() = unpackSensor()
}

@ProtocolMessage
data class WrappedTwin(
    val temperature: Celsius,
    val sensor: Short,
)

/** A packed value as a field of a message. */
@ProtocolMessage
data class Envelope(
    val id: UShort,
    val reading: Reading,
    val tail: UByte,
)

@ProtocolMessage
data class EnvelopeTwin(
    val id: UShort,
    val reading: ReadingTwin,
    val tail: UByte,
)
