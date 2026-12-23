@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.codec.wire

import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.rangeFits
import kotlin.jvm.JvmInline

/**
 * A frame's fixed header: the first byte and the body length. One `Long`. [totalBytes] is the whole
 * frame: this header plus the [remainingLength] bytes after it.
 */
@JvmInline
value class FixedHeader private constructor(
    // bits 0-7 first byte, 8-39 remaining length
    @PublishedApi internal val bits: Long,
) {
    val firstByte: Int get() = (bits and 0xFF).toInt()

    /** The high nibble of the first byte. */
    val typeNibble: Int get() = firstByte ushr 4

    /** The low nibble of the first byte. */
    val flags: Int get() = firstByte and 0x0F

    val remainingLength: Int get() = (bits ushr 8).toInt()

    /** The first byte plus the 1 to 4 bytes of the length. */
    val headerBytes: Int get() = 1 + Vbi.size(remainingLength)

    val totalBytes: Int get() = headerBytes + remainingLength

    override fun toString(): String = "FixedHeader(type=$typeNibble, flags=$flags, remaining=$remainingLength)"

    companion object {
        fun of(
            firstByte: Int,
            remainingLength: Int,
        ): FixedHeader = FixedHeader(firstByte.toLong() or (remainingLength.toLong() shl 8))
    }
}

/**
 * A generated `peek`'s answer: a [FixedHeader] ready to decode, or how many bytes, counted from the
 * frame's first byte, must be offered before asking again. One `Long`.
 */
@JvmInline
value class FramePeek private constructor(
    // >= 0: a FixedHeader's bits; < 0: minus the byte count needed
    @PublishedApi internal val bits: Long,
) {
    inline fun <R> fold(
        ready: (FixedHeader) -> R,
        needAtLeast: (bytes: Int) -> R,
    ): R = if (bits >= 0) ready(header()) else needAtLeast((-bits).toInt())

    @PublishedApi internal fun header(): FixedHeader = FixedHeader.of((bits and 0xFF).toInt(), (bits ushr 8).toInt())

    override fun toString(): String = fold({ "FramePeek.Ready($it)" }, { "FramePeek.NeedAtLeast($it)" })

    companion object {
        fun ready(header: FixedHeader): FramePeek = FramePeek(header.bits)

        fun needAtLeast(bytes: Int): FramePeek = FramePeek(-bytes.toLong())
    }
}

/**
 * The result of [Vbi.read]: a value and its byte count, or the bytes still needed, or a malformed
 * integer. One `Long`.
 */
@JvmInline
value class VbiRead
    @PublishedApi
    internal constructor(
        // >= 0: value | length << 32; INVALID: malformed; otherwise minus the bytes needed past the index
        @PublishedApi internal val bits: Long,
    ) {
        /** The integer is complete and canonical. */
        val complete: Boolean get() = bits >= 0

        /** A fifth byte, or a longer form than the value needs. */
        val malformed: Boolean get() = bits == INVALID

        /** Bytes needed past the index, when neither [complete] nor [malformed]. */
        val needed: Int get() = (-bits).toInt()

        val value: Int get() = (bits and 0xFFFF_FFFFL).toInt()

        val length: Int get() = (bits ushr 32).toInt()

        @PublishedApi internal companion object {
            const val INVALID: Long = Long.MIN_VALUE
        }
    }

/**
 * The variable byte integer: 7 bits per byte, low group first, at most four bytes, shortest form
 * only (MQTT §1.5.5).
 */
object Vbi {
    const val MAX_VALUE: Int = 268_435_455

    /** Encoded size of [value], 1 to 4. */
    fun size(value: Int): Int =
        when {
            value < 128 -> 1
            value < 16_384 -> 2
            value < 2_097_152 -> 3
            else -> 4
        }

    /** Writes [value] (0 to [MAX_VALUE]) in its shortest form. */
    fun write(
        out: WriteBuffer,
        value: Int,
    ) {
        var v = value
        do {
            var b = v and 0x7F
            v = v ushr 7
            if (v > 0) b = b or 0x80
            out.writeByte(b.toByte())
        } while (v > 0)
    }

    /** Reads the integer at absolute [index] of [input], reading no byte at or past [end]. Never moves the position. */
    fun read(
        input: ReadBuffer,
        index: Int,
        end: Int,
    ): VbiRead {
        var value = 0
        var shift = 0
        var i = index
        // per-byte: a varint ends at its own last byte
        while (true) {
            if (i >= end) return VbiRead(-(i - index + 1).toLong())
            val b = input[i].toInt() and 0xFF
            value = value or ((b and 0x7F) shl shift)
            i++
            if (b and 0x80 == 0) {
                val length = i - index
                if (length > 1 && b == 0) return VbiRead(VbiRead.INVALID)
                return VbiRead(value.toLong() or (length.toLong() shl 32))
            }
            shift += 7
            if (shift == 28) return VbiRead(VbiRead.INVALID)
        }
    }
}

/**
 * Runs [block] with [input] narrowed to [length] bytes at [offset] from its position, then
 * restores position and limit. The lent buffer must not escape [block]. A range that does not lie inside
 * the unread bytes is refused with [BufferUnderflowException].
 */
inline fun <R> lend(
    input: ReadBuffer,
    offset: Int,
    length: Int,
    block: (ReadBuffer) -> R,
): R {
    checkLent(input.remaining(), offset, length)
    val position = input.position()
    val limit = input.limit()
    input.position(position + offset)
    input.setLimit(position + offset + length)
    try {
        return block(input)
    } finally {
        input.setLimit(limit)
        input.position(position)
    }
}

/** Checks that `[offset, offset + length)` lies inside the [available] bytes. */
@PublishedApi
internal fun checkLent(
    available: Int,
    offset: Int,
    length: Int,
) {
    if (!rangeFits(offset, length, available)) {
        throw BufferUnderflowException("$length byte(s) at $offset are outside the $available available")
    }
}
