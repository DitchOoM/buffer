package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import kotlin.jvm.JvmInline

/**
 * The outcome of [encodeIfFits], for a unit that goes out whole or not at all (a datagram, a packet,
 * a peer's maximum size): [fold] it into the bytes written, or the unit's minimum size against the room it
 * was given.
 *
 * A value class over one `Long` (bit 63 set means too large; written: the byte count; too large: minimum in
 * bits 31..61, room in bits 0..30), so a check allocates nothing.
 */
@JvmInline
public value class Fit
    @PublishedApi
    internal constructor(
        @PublishedApi internal val bits: Long,
    ) {
        /** Branches on the two outcomes; inline, so the lambdas cost nothing and may `return`. */
        public inline fun <R> fold(
            written: (bytes: ByteCount) -> R,
            tooLarge: (min: ByteCount, room: ByteCount) -> R,
        ): R =
            if (bits >= 0L) {
                written(bits.bytes)
            } else {
                tooLarge(((bits ushr MIN_SHIFT) and FIELD_MASK).bytes, (bits and FIELD_MASK).bytes)
            }

        /** The bytes written, or [UnitTooLargeException] when the unit did not fit. */
        public fun writtenOrThrow(): ByteCount =
            fold(
                written = { it },
                tooLarge = { min, room -> throw UnitTooLargeException(min, room) },
            )

        override fun toString(): String =
            fold(
                written = { "Fit.written($it)" },
                tooLarge = { min, room -> "Fit.tooLarge(min=$min, room=$room)" },
            )

        public companion object {
            @PublishedApi internal const val MIN_SHIFT: Int = 31

            @PublishedApi internal const val FIELD_MASK: Long = (1L shl 31) - 1

            private const val TOO_LARGE_FLAG = Long.MIN_VALUE

            internal fun written(bytes: Int): Fit = Fit(bytes.toLong())

            internal fun tooLarge(
                min: Long,
                room: Int,
            ): Fit = Fit(TOO_LARGE_FLAG or ((if (min > FIELD_MASK) FIELD_MASK else min) shl MIN_SHIFT) or room.toLong())
        }
    }

/** A unit of at least [min] bytes did not fit in [room]. */
public class UnitTooLargeException(
    public val min: ByteCount,
    public val room: ByteCount,
) : IllegalStateException("a unit of at least $min does not fit in $room")

/**
 * Encodes [value] into [buffer] only if it fits what is left of it, for an atomic unit that cannot
 * continue in a next buffer.
 *
 * - The value's maximum is at most the room: it fits, and is written.
 * - Its minimum is over the room: [Fit] says too large, and nothing is encoded.
 * - Otherwise it is encoded into the room; if that overflows, the position is restored and [Fit] says
 *   too large. Nothing partial is left visible.
 *
 * The range is [Codec.wireSize] of [value], so it costs O(1) and allocates nothing.
 */
public fun <T> Codec<T>.encodeIfFits(
    buffer: WriteBuffer,
    value: T,
    context: EncodeContext = EncodeContext.Empty,
): Fit {
    val range = wireSize(value)
    val room = buffer.remaining()
    val min = range.min.inWholeBytes
    if (min > room) return Fit.tooLarge(min, room)
    val max = range.maxOrUnbounded()
    val start = buffer.position()
    if (max >= 0 && max <= room) {
        encode(buffer, value, context)
        return Fit.written(buffer.position() - start)
    }
    return try {
        encode(buffer, value, context)
        Fit.written(buffer.position() - start)
    } catch (
        @Suppress("SwallowedException") overflow: BufferOverflowException,
    ) {
        buffer.position(start)
        Fit.tooLarge(min, room)
    }
}
