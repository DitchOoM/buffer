@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.writeInto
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
 * - Otherwise it is encoded into a pooled scratch chain that counts what does not fit rather than throwing, and copied
 *   across only if it fits; else [Fit] says too large. Nothing partial is left in [buffer], and no exception is
 *   raised or allocated for the overflow.
 *
 * The range is [Encoder.wireSize] of [value], so it costs O(1) and allocates nothing.
 */
public fun <T> Codec<T>.encodeIfFits(
    buffer: WriteBuffer,
    value: T,
    context: EncodeContext = EncodeContext.Empty,
): Fit {
    val range = wireSize(value, context)
    val room = buffer.remaining()
    val min = range.min.inWholeBytes
    if (min > room) return Fit.tooLarge(min, room)
    val max = range.maxOrUnbounded()
    val start = buffer.position()
    if (max >= 0 && max <= room) {
        encode(buffer, value, context)
        return Fit.written(buffer.position() - start)
    }
    return encodeAmbiguous(buffer, value, context, room, min)
}

// The value may or may not fit: encode it into a scratch chain that counts what does not fit instead of throwing,
// then copy it across only if it fits. An overflow is a number the check reads, never an exception.
private fun <T> Codec<T>.encodeAmbiguous(
    buffer: WriteBuffer,
    value: T,
    context: EncodeContext,
    room: Int,
    min: Long,
): Fit {
    val scratch = acquireScratchChain()
    try {
        encode(scratch, value, context)
        val handle = scratch.sealHandle()
        if (handle >= 0L) {
            val segments = byteSegmentsOf(handle)
            try {
                val needed = segments.size.toIntOrThrow()
                if (needed > room) return Fit.tooLarge(min, room)
                segments.writeInto(buffer)
                return Fit.written(needed)
            } finally {
                segments.close()
            }
        }
        if (-handle > room) return Fit.tooLarge(min, room)
        // Past the scratch bound the bytes were counted, not kept: the count is exact and fits the room (a room beyond
        // the bound), so the value is encoded again, directly, where it cannot overflow.
        val start = buffer.position()
        encode(buffer, value, context)
        return Fit.written(buffer.position() - start)
    } finally {
        returnScratchChain(scratch)
    }
}
