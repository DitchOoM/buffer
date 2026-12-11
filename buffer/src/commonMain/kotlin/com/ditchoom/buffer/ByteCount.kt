package com.ditchoom.buffer

import kotlin.jvm.JvmExposeBoxed
import kotlin.jvm.JvmInline

/**
 * A number of bytes: a size, capacity or limit.
 *
 * **The rule for public APIs:** a size or limit a caller configures or receives is a [ByteCount]; a
 * cursor (a position, an index, an offset into a buffer) stays an `Int`. A cursor is a hot-path value
 * bounded by the buffer it points into; a size crosses an API boundary and is easy to confuse with a
 * count of elements or a number of bits.
 *
 * A value class over one `Long`, modelled on `kotlin.time.Duration`: building, adding and comparing
 * allocate nothing. Build one with [bytes], [KiB], [MiB] or [GiB] (binary units: 1 KiB is 1024 B).
 *
 * ```kotlin
 * val frame = 4.KiB + 312.bytes   // 4 KiB and 312 B
 * check(frame > 4.KiB)
 * println(frame)                  // 4.3 KiB
 * buffer.allocate(frame.toIntOrThrow())
 * ```
 *
 * A byte count is never negative: a negative count has no meaning as a size, so [bytes] and the unit
 * builders reject it with [NegativeByteCountException], and [minus] rejects a result below zero (use
 * [coerceAtLeast] or compare first when the difference may be negative). This is deliberately unlike
 * `Duration`, whose negative values express "before". Addition and multiplication saturate at
 * [MAX] rather than wrap, so a limit of "everything" stays "everything".
 *
 * From Java the type is passed boxed.
 */
@JvmInline
@OptIn(ExperimentalStdlibApi::class)
@JvmExposeBoxed
public value class ByteCount internal constructor(
    private val count: Long,
) : Comparable<ByteCount> {
    /** The count as a `Long`. */
    public val inWholeBytes: Long get() = count

    /** Whole KiB in this count, rounded down. */
    public val inWholeKiB: Long get() = count / KIB

    /** Whole MiB in this count, rounded down. */
    public val inWholeMiB: Long get() = count / MIB

    /** Whole GiB in this count, rounded down. */
    public val inWholeGiB: Long get() = count / GIB

    /** This count as an `Int`; a count above [Int.MAX_VALUE] throws [ByteCountOutOfIntRangeException]. For allocation boundaries. */
    public fun toIntOrThrow(): Int {
        if (count > Int.MAX_VALUE) throw ByteCountOutOfIntRangeException(this)
        return count.toInt()
    }

    /** This count as an `Int`, or [Int.MAX_VALUE] when it is larger. For sizing hints, where "too big" and "biggest" read alike. */
    public fun toIntClamped(): Int = if (count > Int.MAX_VALUE) Int.MAX_VALUE else count.toInt()

    /** The sum, saturating at [MAX]. */
    public operator fun plus(other: ByteCount): ByteCount {
        val sum = count + other.count
        return ByteCount(if (sum < 0) Long.MAX_VALUE else sum)
    }

    /** The difference. A result below zero throws [ByteCountUnderflowException]: a size is not negative. */
    public operator fun minus(other: ByteCount): ByteCount {
        if (count < other.count) throw ByteCountUnderflowException(this, other)
        return ByteCount(count - other.count)
    }

    /** This count repeated [factor] times, saturating at [MAX]. A negative [factor] throws [ByteCountInvalidFactorException]. */
    public operator fun times(factor: Int): ByteCount {
        if (factor < 0) throw ByteCountInvalidFactorException(this, factor)
        return ByteCount(saturatingMultiply(count, factor.toLong()))
    }

    /** This count divided by [divisor], rounded down. A [divisor] of zero or less throws [ByteCountInvalidDivisorException]. */
    public operator fun div(divisor: Int): ByteCount {
        if (divisor <= 0) throw ByteCountInvalidDivisorException(this, divisor)
        return ByteCount(count / divisor)
    }

    /** This count, or [minimum] when this is smaller. */
    public fun coerceAtLeast(minimum: ByteCount): ByteCount = if (count < minimum.count) minimum else this

    /** This count, or [maximum] when this is larger. */
    public fun coerceAtMost(maximum: ByteCount): ByteCount = if (count > maximum.count) maximum else this

    override fun compareTo(other: ByteCount): Int = count.compareTo(other.count)

    /**
     * The count in its largest binary unit that does not exceed it (`B`, `KiB`, `MiB`, `GiB`), as
     * a whole number when the count is an exact multiple of that unit and with one decimal digit otherwise,
     * the digit truncated, never rounded up: `312 B`, `4 MiB`, `1.5 KiB`, `1023.9 KiB` (not `1 MiB`).
     */
    override fun toString(): String {
        val unit =
            when {
                count >= GIB -> GIB
                count >= MIB -> MIB
                count >= KIB -> KIB
                else -> return "$count B"
            }
        val name =
            if (unit == GIB) {
                "GiB"
            } else if (unit == MIB) {
                "MiB"
            } else {
                "KiB"
            }
        val remainder = count % unit
        val whole = count / unit
        return if (remainder == 0L) "$whole $name" else "$whole.${remainder * 10 / unit} $name"
    }

    public companion object {
        /** No bytes. */
        public val ZERO: ByteCount = ByteCount(0)

        /** The largest count, `Long.MAX_VALUE` bytes (8 EiB). Saturating arithmetic stops here. */
        public val MAX: ByteCount = ByteCount(Long.MAX_VALUE)

        internal const val KIB: Long = 1L shl 10
        internal const val MIB: Long = 1L shl 20
        internal const val GIB: Long = 1L shl 30

        internal fun saturatingMultiply(
            count: Long,
            factor: Long,
        ): Long = if (count != 0L && factor > Long.MAX_VALUE / count) Long.MAX_VALUE else count * factor
    }
}

/** A [ByteCount] operation that has no byte count as its result; each subclass carries its operands. */
public sealed class ByteCountException(
    message: String,
) : ArithmeticException(message)

/** Thrown by [ByteCount.toIntOrThrow] when the count does not fit an `Int`; [bytes] is the offending count. */
public class ByteCountOutOfIntRangeException(
    public val bytes: ByteCount,
) : ByteCountException("$bytes (${bytes.inWholeBytes} bytes) does not fit an Int")

/** Thrown by [ByteCount.minus] when [subtrahend] exceeds [minuend]. */
public class ByteCountUnderflowException(
    public val minuend: ByteCount,
    public val subtrahend: ByteCount,
) : ByteCountException("a byte count cannot be negative: $minuend - $subtrahend")

/** Thrown by a builder (`n.bytes`, `n.KiB`, ...) given a negative [count]. */
public class NegativeByteCountException(
    public val count: Long,
) : ByteCountException("a byte count cannot be negative: $count")

/** Thrown by [ByteCount.times] when [factor] is negative. */
public class ByteCountInvalidFactorException(
    public val operand: ByteCount,
    public val factor: Int,
) : ByteCountException("a byte count cannot be multiplied by a negative factor: $operand * $factor")

/** Thrown by [ByteCount.div] when [divisor] is zero or negative. */
public class ByteCountInvalidDivisorException(
    public val operand: ByteCount,
    public val divisor: Int,
) : ByteCountException("a byte count cannot be divided by $divisor: $operand / $divisor")

private fun unitBytes(count: Long): ByteCount {
    if (count < 0) throw NegativeByteCountException(count)
    return ByteCount(count)
}

private fun checked(
    count: Long,
    unit: Long,
): ByteCount {
    if (count < 0) throw NegativeByteCountException(count)
    return ByteCount(ByteCount.saturatingMultiply(unit, count))
}

/** This many bytes. A negative count throws [NegativeByteCountException]. */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("bytesOf")
public val Int.bytes: ByteCount get() = unitBytes(toLong())

/** This many bytes. A negative count throws [NegativeByteCountException]. */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("bytesOf")
public val Long.bytes: ByteCount get() = unitBytes(this)

/** This many KiB (1024 bytes). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("kibOf")
public val Int.KiB: ByteCount get() = checked(toLong(), ByteCount.KIB)

/** This many KiB (1024 bytes). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("kibOf")
public val Long.KiB: ByteCount get() = checked(this, ByteCount.KIB)

/** This many MiB (1024 KiB). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("mibOf")
public val Int.MiB: ByteCount get() = checked(toLong(), ByteCount.MIB)

/** This many MiB (1024 KiB). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("mibOf")
public val Long.MiB: ByteCount get() = checked(this, ByteCount.MIB)

/** This many GiB (1024 MiB). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("gibOf")
public val Int.GiB: ByteCount get() = checked(toLong(), ByteCount.GIB)

/** This many GiB (1024 MiB). */
@get:OptIn(ExperimentalStdlibApi::class)
@get:JvmExposeBoxed("gibOf")
public val Long.GiB: ByteCount get() = checked(this, ByteCount.GIB)
