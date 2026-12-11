package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.CharWidth
import com.ditchoom.buffer.TextPolicy
import com.ditchoom.buffer.bytes
import kotlin.jvm.JvmInline

/**
 * What an encoder knows about the encoded size of a value before writing it: exactly [exact], at least
 * [atLeast], at most [atMost], or [between] a minimum and a maximum, plus a [likely] size to allocate for.
 *
 * - `Exact(n)`: the size is `n`.
 * - `AtLeast(min)`: at least `min`, no upper bound (a list, a remaining-bytes tail).
 * - `AtMost(max)`: from 0 to `max`.
 * - `Between(min, max)`: from `min` to `max`.
 *
 * Every form but exact carries a [likely] size, the capacity to allocate first: `min` for an open
 * range, `max` for a bounded one, unless a hint says otherwise. [exact] has no hint to give, and the
 * type has no way to ask for one: the hint is a parameter of [atLeast], [atMost] and [between], never of
 * [exact], and a composed size derives its own hint (see [plus]).
 *
 * ## Packing
 *
 * A value class over one `Long`, so returning, adding and comparing allocate nothing:
 * ```
 * bits 63..58  hint (6 bits)  Between only
 * bits 57..30  max  (28 bits)
 * bits 29..2   min  (28 bits)
 * bits  1..0   tag: 0 Exact, 1 AtLeast, 2 AtMost, 3 Between
 * ```
 * Exact keeps its size in the `min` field. AtLeast keeps `likely - min` in the unused `max` field;
 * AtMost keeps `max - likely` in the unused `min` field (both linear, 0 meaning the default hint).
 * Between keeps its hint in 6 bits on a log scale between `min` and `max`: 0 is the default (`max`),
 * 1..61 step by a constant ratio from `min` upward (about 15% a step across 1 KiB to 4 MiB), computed
 * with integer arithmetic only so every platform packs and reads the same bits. Hints on a Between are
 * therefore approximate; those of AtLeast and AtMost are exact.
 *
 * A field holds at most 2^28 - 1 bytes (256 MiB minus one). Anything larger never fails: a bound above
 * the limit is dropped (a `max` becomes "no maximum"), a `min` above it is lowered to it, which is
 * still a true lower bound. So [exact] of 300 MiB is an AtLeast of 256 MiB minus one.
 *
 * Forms are canonical, so `==` compares sizes: a range with `min == max` is Exact; a bounded range
 * with `min == 0` is AtMost; an unbounded one is AtLeast.
 *
 * Read it with [fold], [min] and [likely]. The maximum is only reachable through [fold]: there is no
 * "unbounded" value standing in for a number.
 */
@JvmInline
public value class WireSize private constructor(
    @PublishedApi internal val bits: Long,
) {
    /** The fewest bytes the value can take. */
    public val min: ByteCount get() = minBytes().bytes

    /**
     * The size to allocate first: the hint when one was given or composed, else [min] for an
     * unbounded size and the maximum for a bounded one. Always within the range.
     */
    public val likely: ByteCount get() = likelyBytes().bytes

    /**
     * Branches on the four forms; inline, so the lambdas cost nothing and may `return`. Each branch
     * receives the [likely] size with its bounds.
     */
    public inline fun <R> fold(
        exact: (size: ByteCount) -> R,
        atLeast: (min: ByteCount, likely: ByteCount) -> R,
        atMost: (max: ByteCount, likely: ByteCount) -> R,
        between: (min: ByteCount, max: ByteCount, likely: ByteCount) -> R,
    ): R =
        when (tag()) {
            TAG_EXACT -> exact(minBytes().bytes)
            TAG_AT_LEAST -> atLeast(minBytes().bytes, likelyBytes().bytes)
            TAG_AT_MOST -> atMost(maxBytes().bytes, likelyBytes().bytes)
            else -> between(minBytes().bytes, maxBytes().bytes, likelyBytes().bytes)
        }

    /**
     * Transitional two-branch read for the generated codecs, which move to the four-branch [fold] with
     * the code generator: [exact] with the byte count when the size is exact, [unknown] otherwise.
     */
    public inline fun <R> fold(
        exact: (bytes: Int) -> R,
        unknown: () -> R,
    ): R = if (tag() == TAG_EXACT) exact(minBytes().toInt()) else unknown()

    /**
     * The sizes of two parts written one after the other. Minimums add; maximums add, and no maximum
     * on either side means none on the result; a sum whose maximum passes 256 MiB has none. The
     * [likely] of the sum is the sum of the parts' [likely] sizes, kept within the result's range.
     */
    public operator fun plus(other: WireSize): WireSize {
        val aMax = maxLong()
        val bMax = other.maxLong()
        return build(
            minBytes() + other.minBytes(),
            if (aMax < 0 || bMax < 0) UNBOUNDED else aMax + bMax,
            likelyBytes() + other.likelyBytes(),
        )
    }

    /**
     * The size of one of two alternatives (a choice, an optional part: `x or exact(0)`). The minimum is
     * the smaller minimum, the maximum the larger maximum (none if either has none), and the
     * [likely] size the larger of the two: capacity for the more demanding alternative.
     */
    public infix fun or(other: WireSize): WireSize {
        if (this == other) return this
        val aMax = maxLong()
        val bMax = other.maxLong()
        return build(
            minOf(minBytes(), other.minBytes()),
            if (aMax < 0 || bMax < 0) UNBOUNDED else maxOf(aMax, bMax),
            maxOf(likelyBytes(), other.likelyBytes()),
        )
    }

    /** This part repeated exactly [count] times. A negative [count] throws [InvalidRepeatCountException]. */
    public operator fun times(count: Int): WireSize = repeated(count, count)

    /**
     * This part repeated from [minCount] to [maxCount] times. Minimum and maximum scale by the counts
     * (past 256 MiB the maximum is dropped); the [likely] size is the part's, times [maxCount]. A negative
     * count, or [maxCount] below [minCount], throws [InvalidRepeatCountException]. The counts are two
     * `Int`s, not an `IntRange`, so that composing allocates nothing.
     */
    public fun repeated(
        minCount: Int,
        maxCount: Int,
    ): WireSize {
        if (minCount < 0 || maxCount < minCount) throw InvalidRepeatCountException(minCount, maxCount)
        return scaled(minCount.toLong(), maxCount.toLong())
    }

    /** This part repeated [minCount] or more times, with no maximum count; [likely] is the part's times [minCount]. */
    public fun repeatedAtLeast(minCount: Int): WireSize {
        if (minCount < 0) throw InvalidRepeatCountException(minCount, Int.MAX_VALUE)
        return scaled(minCount.toLong(), UNBOUNDED)
    }

    private fun scaled(
        minCount: Long,
        maxCount: Long,
    ): WireSize {
        val max = maxLong()
        val newMax =
            when {
                max == 0L || maxCount == 0L -> 0L
                max < 0 || maxCount < 0 -> UNBOUNDED
                else -> max * maxCount
            }
        val countLikely = if (maxCount < 0) minCount else maxCount
        return build(minBytes() * minCount, newMax, likelyBytes() * countLikely)
    }

    override fun toString(): String =
        fold(
            exact = { "WireSize.exact($it)" },
            atLeast = { min, likely -> "WireSize.atLeast($min, likely=$likely)" },
            atMost = { max, likely -> "WireSize.atMost($max, likely=$likely)" },
            between = { min, max, likely -> "WireSize.between($min, $max, likely=$likely)" },
        )

    @PublishedApi
    internal fun tag(): Int = (bits and TAG_MASK).toInt()

    /** The minimum, in bytes. */
    @PublishedApi
    internal fun minBytes(): Long =
        when (tag()) {
            TAG_AT_MOST -> 0L
            else -> (bits ushr MIN_SHIFT) and FIELD_MASK
        }

    /** The maximum in bytes; only called for AtMost and Between. */
    @PublishedApi
    internal fun maxBytes(): Long = (bits ushr MAX_SHIFT) and FIELD_MASK

    /** The maximum in bytes, or -1 when there is none. */
    internal fun maxOrUnbounded(): Long = maxLong()

    /** The maximum in bytes, or [UNBOUNDED]. */
    private fun maxLong(): Long =
        when (tag()) {
            TAG_EXACT -> minBytes()
            TAG_AT_LEAST -> UNBOUNDED
            else -> maxBytes()
        }

    @PublishedApi
    internal fun likelyBytes(): Long =
        when (tag()) {
            TAG_EXACT -> minBytes()
            TAG_AT_LEAST -> minBytes() + ((bits ushr MAX_SHIFT) and FIELD_MASK)
            TAG_AT_MOST -> maxBytes() - ((bits ushr MIN_SHIFT) and FIELD_MASK)
            else -> betweenLikely(minBytes(), maxBytes(), (bits ushr HINT_SHIFT).toInt())
        }

    public companion object {
        /** Nothing is known: at least 0 bytes, no maximum. What an encoder that cannot tell reports. */
        public val Unknown: WireSize = atLeast(ByteCount.ZERO)

        /** Exactly [bytes] bytes. A negative count throws [NegativeWireSizeException]. */
        public fun exact(bytes: Int): WireSize {
            if (bytes < 0) throw NegativeWireSizeException(bytes)
            return build(bytes.toLong(), bytes.toLong(), bytes.toLong())
        }

        /** Exactly [size]. */
        public fun exact(size: ByteCount): WireSize = build(size.inWholeBytes, size.inWholeBytes, size.inWholeBytes)

        /** At least [min], no maximum; [likely] is [min]. */
        public fun atLeast(min: ByteCount): WireSize = build(min.inWholeBytes, UNBOUNDED, min.inWholeBytes)

        /** At least [min], no maximum, most likely [likely] (raised to [min] if smaller). */
        public fun atLeast(
            min: ByteCount,
            likely: ByteCount,
        ): WireSize = build(min.inWholeBytes, UNBOUNDED, likely.inWholeBytes)

        /** From 0 to [max]; [likely] is [max]. */
        public fun atMost(max: ByteCount): WireSize = build(0, max.inWholeBytes, max.inWholeBytes)

        /** From 0 to [max], most likely [likely] (lowered to [max] if larger). */
        public fun atMost(
            max: ByteCount,
            likely: ByteCount,
        ): WireSize = build(0, max.inWholeBytes, likely.inWholeBytes)

        /** From [min] to [max]; [likely] is [max]. [max] below [min] throws [EmptyWireSizeRangeException]. */
        public fun between(
            min: ByteCount,
            max: ByteCount,
        ): WireSize = between(min, max, max)

        /**
         * From [min] to [max], most likely [likely] (moved into the range if outside it). The hint is
         * approximate: about 15% steps across 1 KiB to 4 MiB. [max] below [min] throws [EmptyWireSizeRangeException].
         */
        public fun between(
            min: ByteCount,
            max: ByteCount,
            likely: ByteCount,
        ): WireSize {
            if (max < min) throw EmptyWireSizeRangeException(min, max)
            return build(min.inWholeBytes, max.inWholeBytes, likely.inWholeBytes)
        }

        /**
         * The size of [chars] UTF-16 code units under a text of [width] bytes a char: from `chars * min` to
         * `chars * max` (no maximum when [CharWidth.max] is [Int.MAX_VALUE]), most likely `chars * likelyTenths / 10`.
         * A negative count throws [NegativeWireSizeException].
         */
        public fun text(
            chars: Int,
            width: CharWidth,
        ): WireSize {
            if (chars < 0) throw NegativeWireSizeException(chars)
            val n = chars.toLong()
            val max = if (width.max == Int.MAX_VALUE && n > 0) UNBOUNDED else n * width.max
            return build(n * width.min, max, n * width.likelyTenths / TEN)
        }

        /** The size of [chars] UTF-16 code units under [policy]: [text] with the policy's own [TextPolicy.charWidth]. */
        public fun text(
            chars: Int,
            policy: TextPolicy<*, *>,
        ): WireSize = text(chars, policy.charWidth)

        /** The UTF-8 size of [chars] code units: [text] with [CharWidth.Utf8], from [chars] (all ASCII) to 3 times that, most likely 1.1 times. */
        public fun utf8(chars: Int): WireSize = text(chars, CharWidth.Utf8)

        private const val TEN = 10L

        private const val FIELD_BITS = 28
        private const val FIELD_MASK = (1L shl FIELD_BITS) - 1

        /** The largest size a field holds: 256 MiB minus one byte. */
        private const val FIELD_MAX = FIELD_MASK
        private const val MIN_SHIFT = 2
        private const val MAX_SHIFT = MIN_SHIFT + FIELD_BITS
        private const val HINT_SHIFT = MAX_SHIFT + FIELD_BITS
        private const val TAG_MASK = 3L
        private const val UNBOUNDED = -1L

        /** Between hint steps: 0 is the default (max); 1..HINT_STEPS run from min up to just below max. */
        private const val HINT_STEPS = 61
        private const val LOG_FRACTION_BITS = 16

        @PublishedApi internal const val TAG_EXACT: Int = 0

        @PublishedApi internal const val TAG_AT_LEAST: Int = 1

        @PublishedApi internal const val TAG_AT_MOST: Int = 2

        /**
         * The canonical size for [min], [max] ([UNBOUNDED] for none) and [likely], all raw and unclamped:
         * a bound past the field limit is relaxed (min lowered, max dropped), the hint is moved into the range (an open size whose hint passes the limit keeps its minimum).
         */
        private fun build(
            min: Long,
            max: Long,
            likely: Long,
        ): WireSize {
            val lo = if (min > FIELD_MAX) FIELD_MAX else min
            val hi = if (max > FIELD_MAX) UNBOUNDED else max
            val top = if (hi < 0) FIELD_MAX else hi
            // A hint past the field limit cannot be held: an unbounded size falls back to its minimum.
            val hint =
                if (likely < lo) {
                    lo
                } else if (likely > top) {
                    (if (hi < 0) lo else top)
                } else {
                    likely
                }
            return when {
                hi < 0 -> WireSize(1L or (lo shl MIN_SHIFT) or ((hint - lo) shl MAX_SHIFT))
                hi == lo -> WireSize(lo shl MIN_SHIFT)
                lo == 0L -> WireSize(2L or ((hi - hint) shl MIN_SHIFT) or (hi shl MAX_SHIFT))
                else -> WireSize(3L or (lo shl MIN_SHIFT) or (hi shl MAX_SHIFT) or (betweenStep(lo, hi, hint).toLong() shl HINT_SHIFT))
            }
        }

        /**
         * The Between step for [likely]: 0 (the default, [max]) when it is at or past the top, else
         * 1..[HINT_STEPS] placing it on the log scale over (x + 1) from [min] to [max]. Integer-only, so the
         * same on every platform.
         */
        private fun betweenStep(
            min: Long,
            max: Long,
            likely: Long,
        ): Int {
            if (likely >= max) return 0
            val low = log2Fixed(min + 1)
            val span = log2Fixed(max + 1) - low
            val offset = log2Fixed(likely + 1) - low
            val step = 1 + ((offset * HINT_STEPS + span / 2) / span).toInt()
            return if (step > HINT_STEPS) 0 else step
        }

        /** The size at [step] (1..[HINT_STEPS]): the smallest value whose log is at least the step's, or the one below it if nearer. */
        private fun betweenLikely(
            min: Long,
            max: Long,
            step: Int,
        ): Long {
            if (step == 0) return max
            val low = log2Fixed(min + 1)
            val target = low + (log2Fixed(max + 1) - low) * (step - 1) / HINT_STEPS
            var lo = min
            var hi = max
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (log2Fixed(mid + 1) >= target) hi = mid else lo = mid + 1
            }
            return if (lo > min && target - log2Fixed(lo) < log2Fixed(lo + 1) - target) lo - 1 else lo
        }

        /**
         * log2 of [x] (at least 1) in fixed point: the integer part above [LOG_FRACTION_BITS], 16 fraction bits
         * below, by repeated squaring of the mantissa. Integer arithmetic only; non-decreasing in [x].
         */
        private fun log2Fixed(x: Long): Long {
            val exponent = 63 - x.countLeadingZeroBits()
            var mantissa = if (exponent >= 30) x ushr (exponent - 30) else x shl (30 - exponent)
            var fraction = 0L
            repeat(LOG_FRACTION_BITS) {
                mantissa = (mantissa * mantissa) ushr 30
                fraction = fraction shl 1
                if (mantissa >= (1L shl 31)) {
                    mantissa = mantissa ushr 1
                    fraction = fraction or 1L
                }
            }
            return (exponent.toLong() shl LOG_FRACTION_BITS) or fraction
        }
    }
}

/** A [WireSize] built from a negative byte or character count. */
public class NegativeWireSizeException(
    public val count: Int,
) : IllegalArgumentException("a wire size cannot be negative: $count")

/** [WireSize.between] given a [max] below its [min]. */
public class EmptyWireSizeRangeException(
    public val min: ByteCount,
    public val max: ByteCount,
) : IllegalArgumentException("a wire size range is empty: $min..$max")

/** [WireSize.repeated] or [WireSize.repeatedAtLeast] given a negative count, or a [maxCount] below [minCount]. */
public class InvalidRepeatCountException(
    public val minCount: Int,
    public val maxCount: Int,
) : IllegalArgumentException("an invalid repeat count: $minCount..$maxCount")
