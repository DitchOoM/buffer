package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.reverseBytes

/**
 * Unsigned LEB128 for a non-negative `Int` of at most [maxBytes] bytes (1 to 4, so values below 2^28 at most): 7
 * value bits a byte, low group first, the high bit set on every byte but the last. The range is `between(1, maxBytes)`,
 * and [maxBytes] is also the decode limit: a longer sequence is a [Leb128OverlongException]. With `maxBytes = 4` it is
 * the encoding of a protocol's variable byte integer, with no protocol named here.
 *
 * Encoding is minimal; decoding accepts a non-minimal sequence within [maxBytes] (a protocol that forbids one checks
 * the width itself). Decoding reads four bytes in one access when they are there, and one at a time near the end of
 * the buffer.
 */
class Leb128IntCodec(
    val maxBytes: ByteCount,
) : IntScalarCodec {
    // The decode loop counts bytes against the width, so the width is one Int read.
    private val width: Int = maxBytes.toIntOrThrow()

    init {
        if (width !in 1..MAX_INT_BYTES) throw InvalidLeb128WidthException(maxBytes, MAX_INT_BYTES.bytes)
    }

    override val wireSize: WireSize = WireSize.between(1.bytes, maxBytes)

    override fun intSize(value: Int): Int {
        if (value < 0 || value >= (1 shl (VALUE_BITS * width))) throw Leb128ValueException(value.toLong(), maxBytes)
        val bits = Int.SIZE_BITS - value.countLeadingZeroBits()
        return if (bits == 0) 1 else (bits + VALUE_BITS - 1) / VALUE_BITS
    }

    override fun writeInt(
        buffer: WriteBuffer,
        value: Int,
    ) {
        intSize(value)
        var rest = value
        while (rest >= CONTINUATION) {
            buffer.writeByte(((rest and VALUE_MASK) or CONTINUATION).toByte())
            rest = rest ushr VALUE_BITS
        }
        buffer.writeByte(rest.toByte())
    }

    override fun readInt(buffer: ReadBuffer): Int {
        val start = buffer.position()
        if (buffer.remaining() >= Int.SIZE_BYTES) {
            val raw = buffer.getInt(start)
            val w = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) raw.reverseBytes() else raw
            val stops = w.inv() and CONTINUATION_BITS
            if (stops == 0) throw Leb128OverlongException(start, maxBytes)
            val length = stops.countTrailingZeroBits() / Byte.SIZE_BITS + 1
            if (length > width) throw Leb128OverlongException(start, maxBytes)
            val gathered =
                (w and 0x7F) or ((w shr 1) and 0x3F80) or ((w shr 2) and 0x1FC000) or ((w shr 3) and 0xFE00000)
            buffer.position(start + length)
            return gathered and ((1 shl (VALUE_BITS * length)) - 1)
        }
        var result = 0
        var shift = 0
        for (i in 1..width) {
            val b = buffer.readByte().toInt() and BYTE_MASK
            result = result or ((b and VALUE_MASK) shl shift)
            if (b and CONTINUATION == 0) return result
            shift += VALUE_BITS
        }
        throw Leb128OverlongException(start, maxBytes)
    }

    private companion object {
        const val MAX_INT_BYTES = 4
        const val CONTINUATION_BITS = -0x7f7f7f80 // 0x80808080
    }
}

/**
 * Unsigned LEB128 for a non-negative `Long` of at most [maxBytes] bytes (1 to 9, so values below 2^63 at most), as
 * [Leb128IntCodec]. Decoding reads eight bytes in one access when they are there.
 */
class Leb128LongCodec(
    val maxBytes: ByteCount,
) : LongScalarCodec {
    // The decode loop counts bytes against the width, so the width is one Int read.
    private val width: Int = maxBytes.toIntOrThrow()

    init {
        if (width !in 1..MAX_LONG_BYTES) throw InvalidLeb128WidthException(maxBytes, MAX_LONG_BYTES.bytes)
    }

    override val wireSize: WireSize = WireSize.between(1.bytes, maxBytes)

    override fun longSize(value: Long): Int {
        if (value < 0 ||
            (width < MAX_LONG_BYTES && value >= (1L shl (VALUE_BITS * width)))
        ) {
            throw Leb128ValueException(value, maxBytes)
        }
        val bits = Long.SIZE_BITS - value.countLeadingZeroBits()
        return if (bits == 0) 1 else (bits + VALUE_BITS - 1) / VALUE_BITS
    }

    override fun writeLong(
        buffer: WriteBuffer,
        value: Long,
    ) {
        longSize(value)
        var rest = value
        while (rest >= CONTINUATION) {
            buffer.writeByte(((rest.toInt() and VALUE_MASK) or CONTINUATION).toByte())
            rest = rest ushr VALUE_BITS
        }
        buffer.writeByte(rest.toByte())
    }

    override fun readLong(buffer: ReadBuffer): Long {
        val start = buffer.position()
        if (buffer.remaining() >= Long.SIZE_BYTES) {
            val raw = buffer.getLong(start)
            val w = if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) raw.reverseBytes() else raw
            val stops = w.inv() and CONTINUATION_BITS
            if (stops != 0L) {
                val length = stops.countTrailingZeroBits() / Byte.SIZE_BITS + 1
                if (length > width) throw Leb128OverlongException(start, maxBytes)
                val gathered =
                    (w and 0x7FL) or ((w shr 1) and 0x3F80L) or ((w shr 2) and 0x1FC000L) or ((w shr 3) and 0xFE00000L) or
                        ((w shr 4) and 0x7F0000000L) or ((w shr 5) and 0x3F800000000L) or ((w shr 6) and 0x1FC0000000000L) or
                        ((w shr 7) and 0xFE000000000000L)
                buffer.position(start + length)
                return gathered and ((1L shl (VALUE_BITS * length)) - 1)
            }
        }
        var result = 0L
        var shift = 0
        for (i in 1..width) {
            val b = buffer.readByte().toInt() and BYTE_MASK
            result = result or ((b and VALUE_MASK).toLong() shl shift)
            if (b and CONTINUATION == 0) return result
            shift += VALUE_BITS
        }
        throw Leb128OverlongException(start, maxBytes)
    }

    private companion object {
        const val MAX_LONG_BYTES = 9
        const val CONTINUATION_BITS = -0x7f7f7f7f7f7f7f80L // 0x8080808080808080
    }
}

private const val VALUE_BITS = 7
private const val VALUE_MASK = 0x7F
private const val CONTINUATION = 0x80
private const val BYTE_MASK = 0xFF

/** A LEB128 sequence at [bufferPosition] was still continuing after [maxBytes] bytes. */
class Leb128OverlongException(
    bufferPosition: Int,
    val maxBytes: ByteCount,
) : DecodeException(
        "Leb128",
        bufferPosition,
        "a value ending within ${maxBytes.inWholeBytes} bytes",
        "a sequence still continuing",
    )

/** [value] is negative or does not fit [maxBytes] LEB128 bytes. */
class Leb128ValueException(
    val value: Long,
    val maxBytes: ByteCount,
) : EncodeException("Leb128", "$value does not fit ${maxBytes.inWholeBytes} LEB128 bytes")

/** A LEB128 codec was asked for [maxBytes] bytes; it holds 1 to [limit]. */
class InvalidLeb128WidthException(
    val maxBytes: ByteCount,
    val limit: ByteCount,
) : IllegalArgumentException("LEB128 width ${maxBytes.inWholeBytes} is outside 1..${limit.inWholeBytes}")
