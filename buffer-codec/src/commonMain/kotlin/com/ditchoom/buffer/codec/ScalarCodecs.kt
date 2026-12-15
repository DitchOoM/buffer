package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.reverseBytes

/**
 * A [BoundedCodec] for a single scalar (what `@UseCodec` names on a scalar field): a static range, the exact size
 * of a value in O(1), and a read or write that touches the buffer in one wide access. A custom scalar codec is as
 * fast as a built-in; the built-ins are in [FixedIntCodec], [FixedLongCodec], [FixedFloatCodec] and [Leb128Codec].
 *
 * `Int` and `Long` have their own specialisations, [IntScalarCodec] and [LongScalarCodec], whose primitive members
 * never box.
 */
interface ScalarCodec<T> : BoundedCodec<T> {
    /** The exact encoded size of [value], in O(1). */
    fun sizeOf(value: T): ByteCount

    override fun wireSize(
        value: T,
        context: EncodeContext,
    ): WireSize = WireSize.exact(sizeOf(value))
}

/** A [ScalarCodec] of `Int` with primitive [readInt], [writeInt] and [intSize], so a caller holding it never boxes. */
interface IntScalarCodec : ScalarCodec<Int> {
    /** Reads one value at the position. */
    fun readInt(buffer: ReadBuffer): Int

    /** Writes [value] at the position. */
    fun writeInt(
        buffer: WriteBuffer,
        value: Int,
    )

    /** The exact encoded size of [value] in bytes. */
    fun intSize(value: Int): Int

    override fun sizeOf(value: Int): ByteCount = intSize(value).bytes

    override fun wireSize(
        value: Int,
        context: EncodeContext,
    ): WireSize = WireSize.exact(intSize(value).bytes)

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Int = readInt(buffer)

    override fun encode(
        buffer: WriteBuffer,
        value: Int,
        context: EncodeContext,
    ) = writeInt(buffer, value)
}

/** A [ScalarCodec] of `Long` with primitive [readLong], [writeLong] and [longSize], so a caller holding it never boxes. */
interface LongScalarCodec : ScalarCodec<Long> {
    /** Reads one value at the position. */
    fun readLong(buffer: ReadBuffer): Long

    /** Writes [value] at the position. */
    fun writeLong(
        buffer: WriteBuffer,
        value: Long,
    )

    /** The exact encoded size of [value] in bytes. */
    fun longSize(value: Long): Int

    override fun sizeOf(value: Long): ByteCount = longSize(value).bytes

    override fun wireSize(
        value: Long,
        context: EncodeContext,
    ): WireSize = WireSize.exact(longSize(value).bytes)

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Long = readLong(buffer)

    override fun encode(
        buffer: WriteBuffer,
        value: Long,
        context: EncodeContext,
    ) = writeLong(buffer, value)
}

/** Whether a fixed-width integer's top bit is a sign. */
enum class Signedness { Signed, Unsigned }

/**
 * A fixed-width integer of 1 to 4 bytes in either byte order, read and written as one wide access. Build one with
 * [of]; a 4-byte unsigned value does not fit an `Int`, so [FixedLongCodec.uint32] holds it.
 */
class FixedIntCodec private constructor(
    private val width: Int,
    private val order: ByteOrder,
    private val signedness: Signedness,
) : IntScalarCodec {
    override val wireSize: WireSize = WireSize.exact(width.bytes)

    override fun intSize(value: Int): Int = width

    override fun readInt(buffer: ReadBuffer): Int {
        val swap = buffer.byteOrder != order
        return when (width) {
            1 -> if (signedness == Signedness.Signed) buffer.readByte().toInt() else buffer.readByte().toInt() and BYTE_MASK
            2 -> {
                val raw = buffer.readShort()
                val short = if (swap) raw.reverseBytes() else raw
                if (signedness == Signedness.Signed) short.toInt() else short.toInt() and SHORT_MASK
            }
            3 -> {
                val b0 = buffer.readByte().toInt() and BYTE_MASK
                val b1 = buffer.readByte().toInt() and BYTE_MASK
                val b2 = buffer.readByte().toInt() and BYTE_MASK
                val unsigned = if (order == ByteOrder.BIG_ENDIAN) (b0 shl 16) or (b1 shl 8) or b2 else (b2 shl 16) or (b1 shl 8) or b0
                if (signedness == Signedness.Signed && unsigned and SIGN_24 != 0) unsigned or SIGN_EXTEND_24 else unsigned
            }
            else -> {
                val raw = buffer.readInt()
                if (swap) raw.reverseBytes() else raw
            }
        }
    }

    override fun writeInt(
        buffer: WriteBuffer,
        value: Int,
    ) {
        val swap = buffer.byteOrder != order
        when (width) {
            1 -> buffer.writeByte(value.toByte())
            2 -> buffer.writeShort(if (swap) value.toShort().reverseBytes() else value.toShort())
            3 ->
                if (order == ByteOrder.BIG_ENDIAN) {
                    buffer.writeByte((value shr 16).toByte())
                    buffer.writeByte((value shr 8).toByte())
                    buffer.writeByte(value.toByte())
                } else {
                    buffer.writeByte(value.toByte())
                    buffer.writeByte((value shr 8).toByte())
                    buffer.writeByte((value shr 16).toByte())
                }
            else -> buffer.writeInt(if (swap) value.reverseBytes() else value)
        }
    }

    companion object {
        private const val BYTE_MASK = 0xFF
        private const val SHORT_MASK = 0xFFFF
        private const val SIGN_24 = 0x800000
        private const val SIGN_EXTEND_24 = -0x1000000

        /** The unsigned 8-bit integer: 0..255. */
        val uint8: FixedIntCodec = FixedIntCodec(1, ByteOrder.BIG_ENDIAN, Signedness.Unsigned)

        /** The signed 8-bit integer: -128..127. */
        val int8: FixedIntCodec = FixedIntCodec(1, ByteOrder.BIG_ENDIAN, Signedness.Signed)

        /** The unsigned 16-bit integer in [order]. */
        fun uint16(order: ByteOrder): FixedIntCodec = FixedIntCodec(2, order, Signedness.Unsigned)

        /** The signed 16-bit integer in [order]. */
        fun int16(order: ByteOrder): FixedIntCodec = FixedIntCodec(2, order, Signedness.Signed)

        /** The unsigned 24-bit integer in [order]. */
        fun uint24(order: ByteOrder): FixedIntCodec = FixedIntCodec(3, order, Signedness.Unsigned)

        /** The signed 24-bit integer in [order]. */
        fun int24(order: ByteOrder): FixedIntCodec = FixedIntCodec(3, order, Signedness.Signed)

        /** The signed 32-bit integer in [order]. */
        fun int32(order: ByteOrder): FixedIntCodec = FixedIntCodec(4, order, Signedness.Signed)
    }
}

/** A fixed-width integer of 4 (unsigned) or 8 (signed) bytes as a `Long`, in either byte order. */
class FixedLongCodec private constructor(
    private val width: Int,
    private val order: ByteOrder,
) : LongScalarCodec {
    override val wireSize: WireSize = WireSize.exact(width.bytes)

    override fun longSize(value: Long): Int = width

    override fun readLong(buffer: ReadBuffer): Long {
        val swap = buffer.byteOrder != order
        return if (width == 4) {
            val raw = buffer.readInt()
            (if (swap) raw.reverseBytes() else raw).toLong() and UINT_MASK
        } else {
            val raw = buffer.readLong()
            if (swap) raw.reverseBytes() else raw
        }
    }

    override fun writeLong(
        buffer: WriteBuffer,
        value: Long,
    ) {
        val swap = buffer.byteOrder != order
        if (width == 4) {
            val int = value.toInt()
            buffer.writeInt(if (swap) int.reverseBytes() else int)
        } else {
            buffer.writeLong(if (swap) value.reverseBytes() else value)
        }
    }

    companion object {
        private const val UINT_MASK = 0xFFFFFFFFL

        /** The unsigned 32-bit integer in [order]: 0..4294967295. */
        fun uint32(order: ByteOrder): FixedLongCodec = FixedLongCodec(4, order)

        /** The signed 64-bit integer in [order]. */
        fun int64(order: ByteOrder): FixedLongCodec = FixedLongCodec(8, order)
    }
}

/** An IEEE 754 float of 4 or 8 bytes in either byte order. Boxes, as [Float] and [Double] are generic here. */
class FixedFloatCodec<T : Any> private constructor(
    private val width: Int,
    private val order: ByteOrder,
    private val toBits: (T) -> Long,
    private val fromBits: (Long) -> T,
) : ScalarCodec<T> {
    override val wireSize: WireSize = WireSize.exact(width.bytes)

    override fun sizeOf(value: T): ByteCount = width.bytes

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): T {
        val swap = buffer.byteOrder != order
        return if (width == 4) {
            val raw = buffer.readInt()
            fromBits((if (swap) raw.reverseBytes() else raw).toLong())
        } else {
            val raw = buffer.readLong()
            fromBits(if (swap) raw.reverseBytes() else raw)
        }
    }

    override fun encode(
        buffer: WriteBuffer,
        value: T,
        context: EncodeContext,
    ) {
        val swap = buffer.byteOrder != order
        val bits = toBits(value)
        if (width == 4) {
            val int = bits.toInt()
            buffer.writeInt(if (swap) int.reverseBytes() else int)
        } else {
            buffer.writeLong(if (swap) bits.reverseBytes() else bits)
        }
    }

    companion object {
        /** The 32-bit float in [order]. */
        fun float32(order: ByteOrder): FixedFloatCodec<Float> =
            FixedFloatCodec(4, order, { it.toRawBits().toLong() }, { Float.fromBits(it.toInt()) })

        /** The 64-bit float in [order]. */
        fun float64(order: ByteOrder): FixedFloatCodec<Double> = FixedFloatCodec(8, order, { it.toRawBits() }, { Double.fromBits(it) })
    }
}
