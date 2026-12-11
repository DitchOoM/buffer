package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.MiB
import com.ditchoom.buffer.NegativeByteCountException
import com.ditchoom.buffer.bytes
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

private const val HINT_UTF8_100 = 109L

class WireSizeTest {
    private val limit = (1L shl 28) - 1

    private data class Parts(
        val form: String,
        val min: Long,
        val max: Long,
        val likely: Long,
    )

    private fun parts(size: WireSize): Parts =
        size.fold(
            exact = { Parts("exact", it.inWholeBytes, it.inWholeBytes, it.inWholeBytes) },
            atLeast = { min, likely -> Parts("atLeast", min.inWholeBytes, -1, likely.inWholeBytes) },
            atMost = { max, likely -> Parts("atMost", 0, max.inWholeBytes, likely.inWholeBytes) },
            between = { min, max, likely -> Parts("between", min.inWholeBytes, max.inWholeBytes, likely.inWholeBytes) },
        )

    private fun randomSize(random: Random): WireSize {
        val a = random.nextLong(0, 5000)
        val b = a + random.nextLong(0, 5000)
        val likely = random.nextLong(a, b + 1).bytes
        return when (random.nextInt(8)) {
            0 -> WireSize.exact(a.bytes)
            1 -> WireSize.atLeast(a.bytes)
            2 -> WireSize.atLeast(a.bytes, likely)
            3 -> WireSize.atMost(b.bytes)
            4 -> WireSize.atMost(b.bytes, likely)
            5 -> WireSize.between(a.bytes, b.bytes)
            else -> WireSize.between(a.bytes, b.bytes, likely)
        }
    }

    // Exact has no hint by construction: `exact` takes no likely, and nothing in the API sets a hint on a built
    // size; `WireSize.exact(1).likely(2)` does not compile because `likely` is a property, not a function.
    @Test
    fun exactHasNoHintOfItsOwn() {
        val exact = parts(WireSize.exact(100.bytes))
        assertEquals(Parts("exact", 100, 100, 100), exact)
        assertEquals(100.bytes, WireSize.exact(100.bytes).likely)
        assertEquals(WireSize.exact(100.bytes), WireSize.between(100.bytes, 100.bytes, 100.bytes))
    }

    @Test
    fun everyFormRoundTripsAtTheFieldLimits() {
        for (n in listOf(0L, 1L, 2L, 1000L, limit - 1, limit)) {
            assertEquals(Parts("exact", n, n, n), parts(WireSize.exact(n.bytes)), "exact $n")
            assertEquals(Parts("atLeast", n, -1, n), parts(WireSize.atLeast(n.bytes)), "atLeast $n")
            assertEquals(n.bytes, WireSize.atLeast(n.bytes).min)
            if (n > 0) {
                assertEquals(Parts("atMost", 0, n, n), parts(WireSize.atMost(n.bytes)), "atMost $n")
                assertEquals(Parts("between", 0, n, n).copy(form = "atMost"), parts(WireSize.between(0.bytes, n.bytes)))
            }
            if (n > 1) {
                assertEquals(Parts("between", 1, n, n), parts(WireSize.between(1.bytes, n.bytes)), "between 1..$n")
                assertEquals(Parts("between", 1, n, 1), parts(WireSize.between(1.bytes, n.bytes, 1.bytes)), "between 1..$n hint 1")
            }
            assertEquals(
                Parts("atLeast", 1.coerceAtMost(n.toInt()).toLong(), -1, n),
                parts(WireSize.atLeast(1.bytes.coerceAtMost(n.bytes), n.bytes)),
            )
            assertEquals(
                Parts("atMost", 0, n, 1.coerceAtMost(n.toInt()).toLong()).copy(
                    form =
                        if (n ==
                            0L
                        ) {
                            "exact"
                        } else {
                            "atMost"
                        },
                ),
                parts(WireSize.atMost(n.bytes, 1.bytes)),
            )
        }
    }

    @Test
    fun valuesPast256MiBRelaxInsteadOfFailing() {
        val boundary = 256.MiB
        assertEquals(Parts("atLeast", limit, -1, limit), parts(WireSize.exact(boundary)))
        assertEquals(Parts("atLeast", limit, -1, limit), parts(WireSize.exact(ByteCount.MAX)))
        assertEquals(Parts("atLeast", 5, -1, 5), parts(WireSize.between(5.bytes, boundary)))
        assertEquals(Parts("atLeast", 0, -1, 0), parts(WireSize.atMost(boundary)))
        assertEquals(Parts("atLeast", limit, -1, limit), parts(WireSize.atLeast(boundary)))
        assertEquals(Parts("atLeast", limit, -1, limit), parts(WireSize.between(boundary, boundary + 1.bytes)))
        assertEquals(WireSize.atLeast(0.bytes), WireSize.atMost(ByteCount.MAX))
    }

    @Test
    fun likelyIsMovedIntoTheRange() {
        assertEquals(10.bytes, WireSize.atLeast(10.bytes, 3.bytes).likely)
        assertEquals(10.bytes, WireSize.atMost(10.bytes, 30.bytes).likely)
        assertEquals(20.bytes, WireSize.between(10.bytes, 20.bytes, 99.bytes).likely)
        assertEquals(10.bytes, WireSize.between(10.bytes, 20.bytes, 1.bytes).likely)
        assertEquals(10.bytes, WireSize.between(10.bytes, 20.bytes).min)
        val empty = assertFailsWith<EmptyWireSizeRangeException> { WireSize.between(20.bytes, 10.bytes) }
        assertEquals(20.bytes to 10.bytes, empty.min to empty.max)
    }

    @Test
    fun defaultLikelyIsMinWhenOpenAndMaxWhenBounded() {
        assertEquals(7.bytes, WireSize.atLeast(7.bytes).likely)
        assertEquals(9.bytes, WireSize.atMost(9.bytes).likely)
        assertEquals(9.bytes, WireSize.between(3.bytes, 9.bytes).likely)
    }

    @Test
    fun openHintsAreExactAndBetweenHintsAreTheSameOnEveryPlatform() {
        assertEquals(1234.bytes, WireSize.atLeast(1.bytes, 1234.bytes).likely)
        assertEquals(1234.bytes, WireSize.atMost(5000.bytes, 1234.bytes).likely)
        // Integer-only hint math: these values are identical on every platform.
        val table =
            listOf(
                Triple(1.KiB, 4.MiB, 2.KiB) to 2026L,
                Triple(1.KiB, 4.MiB, 4.KiB) to 4006L,
                Triple(1.KiB, 4.MiB, 64.KiB) to 61246L,
                Triple(1.KiB, 4.MiB, 1.MiB) to 1072840L,
                Triple(1.KiB, 4.MiB, 3.MiB) to 3193258L,
                Triple(100.bytes, 300.bytes, 110.bytes) to 109L,
                Triple(1.bytes, 1000.bytes, 10.bytes) to 10L,
                Triple(1.KiB, 64.KiB, 8.KiB) to 7920L,
                Triple(10.bytes, 20.bytes, 15.bytes) to 15L,
            )
        // The packed bits too: the same Long on every platform.
        assertEquals(8939645260330438659L, WireSize.between(1.KiB, 4.MiB, 64.KiB).bits)
        assertEquals(1729382579032818067L, WireSize.between(100.bytes, 300.bytes, 110.bytes).bits)
        assertEquals(1.KiB, WireSize.between(1.KiB, 4.MiB, 1.KiB).likely)
        assertEquals(4.MiB, WireSize.between(1.KiB, 4.MiB, 4.MiB).likely)
        for ((range, expected) in table) {
            val (min, max, want) = range
            assertEquals(expected.bytes, WireSize.between(min, max, want).likely, "$min..$max hint $want")
        }
        // Across 1 KiB..4 MiB the nearest step is within ~7.3% of the request, one step (15%) at worst.
        val random = Random(42)
        repeat(2000) {
            val min = random.nextLong(1024, 4 * 1024 * 1024 / 2)
            val max = random.nextLong(min + 1, 4L * 1024 * 1024)
            val want = random.nextLong(min, max + 1)
            val size = WireSize.between(min.bytes, max.bytes, want.bytes)
            val got = size.likely.inWholeBytes
            assertTrue(got in min..max)
            val ratio = (got + 1).toDouble() / (want + 1)
            if (ratio >= 1.15 || ratio <= 1 / 1.15) fail("min=$min max=$max want=$want got=$got")
            // Re-hinting with the value read back changes nothing: the stored step is a fixed point.
            assertEquals(size, WireSize.between(min.bytes, max.bytes, size.likely))
        }
    }

    @Test
    fun utf8SizesText() {
        assertEquals(Parts("between", 100, 300, HINT_UTF8_100), parts(WireSize.utf8(100)))
        assertEquals(Parts("exact", 0, 0, 0), parts(WireSize.utf8(0)))
        assertEquals(Parts("between", 5, 15, 5), parts(WireSize.utf8(5)))
        // 3 * 100M passes 256 MiB: no maximum; the hint, 110M, is still held.
        assertEquals(Parts("atLeast", 100_000_000, -1, 110_000_000), parts(WireSize.utf8(100_000_000)))
        assertEquals(-1, assertFailsWith<NegativeWireSizeException> { WireSize.utf8(-1) }.count)
    }

    @Test
    fun sequenceRules() {
        assertEquals(WireSize.exact(7.bytes), WireSize.exact(3.bytes) + WireSize.exact(4.bytes))
        assertEquals(
            Parts("between", 4, 12, 10),
            parts(WireSize.between(1.bytes, 5.bytes, 3.bytes) + WireSize.between(3.bytes, 7.bytes, 7.bytes)),
        )
        assertEquals(Parts("atLeast", 5, -1, 5), parts(WireSize.exact(2.bytes) + WireSize.atLeast(3.bytes)))
        assertEquals(Parts("atMost", 0, 9, 9), parts(WireSize.atMost(4.bytes) + WireSize.atMost(5.bytes)))
        assertEquals(Parts("atLeast", 0, -1, 0), parts(WireSize.exact(0.bytes) + WireSize.atLeast(0.bytes)))
        // 200 MiB is held exactly; two of them pass 256 MiB: the maximum goes, the minimum is lowered to the limit.
        val big = WireSize.exact(200.MiB)
        assertEquals(Parts("exact", 200L * 1024 * 1024, 200L * 1024 * 1024, 200L * 1024 * 1024), parts(big))
        assertEquals(Parts("atLeast", limit, -1, limit), parts(big + big))
    }

    @Test
    fun choiceRules() {
        assertEquals(Parts("atMost", 0, 8, 8), parts(WireSize.exact(0.bytes) or WireSize.exact(8.bytes)))
        assertEquals(Parts("atLeast", 2, -1, 9), parts(WireSize.exact(5.bytes) or WireSize.atLeast(2.bytes, 9.bytes)))
        assertEquals(Parts("between", 2, 9, 9), parts(WireSize.exact(2.bytes) or WireSize.exact(9.bytes)).copy(form = "between"))
    }

    @Test
    fun repetitionRules() {
        assertEquals(WireSize.exact(12.bytes), WireSize.exact(4.bytes) * 3)
        assertEquals(WireSize.exact(0.bytes), WireSize.exact(4.bytes) * 0)
        assertEquals(Parts("between", 4, 20, 20), parts(WireSize.exact(4.bytes).repeated(1, 5)))
        assertEquals(Parts("atLeast", 8, -1, 8), parts(WireSize.exact(4.bytes).repeatedAtLeast(2)))
        assertEquals(Parts("atMost", 0, 20, 20), parts(WireSize.exact(4.bytes).repeated(0, 5)))
        assertEquals(WireSize.exact(0.bytes), WireSize.atLeast(0.bytes).repeated(0, 0))
        assertEquals(WireSize.exact(0.bytes), WireSize.exact(0.bytes).repeatedAtLeast(3))
        assertEquals(Parts("atLeast", limit, -1, limit), parts(WireSize.exact(1.MiB - 1.bytes) * 300))
        assertEquals(-1, assertFailsWith<InvalidRepeatCountException> { WireSize.exact(1.bytes) * -1 }.minCount)
        val inverted = assertFailsWith<InvalidRepeatCountException> { WireSize.exact(1.bytes).repeated(3, 2) }
        assertEquals(3 to 2, inverted.minCount to inverted.maxCount)
    }

    @Test
    fun sequenceIsAssociativeAndCommutativeOnBounds() {
        val random = Random(20261210)
        repeat(3000) {
            val a = randomSize(random)
            val b = randomSize(random)
            val c = randomSize(random)
            val left = parts((a + b) + c)
            val right = parts(a + (b + c))
            // A message is built only on failure: formatting three sizes on every iteration made this test slow on
            // Kotlin/JS (an emulated Long per field), past Mocha's 2 s timeout on a CI runner.
            if (left.min != right.min || left.max != right.max) fail("(a + b) + c != a + (b + c) for $a $b $c")
            val ab = parts(a + b)
            val ba = parts(b + a)
            assertEquals(ab.min, ba.min)
            assertEquals(ab.max, ba.max)
            assertEquals(ab.likely, ba.likely)
            assertEquals(parts(a).min + parts(b).min, ab.min)
        }
    }

    @Test
    fun choiceIsIdempotentCommutativeAndBoundsBoth() {
        val random = Random(7)
        repeat(3000) {
            val a = randomSize(random)
            val b = randomSize(random)
            assertEquals(a, a or a)
            val ab = parts(a or b)
            assertEquals(ab.min, parts(b or a).min)
            assertEquals(ab.max, parts(b or a).max)
            assertTrue(ab.min <= parts(a).min && ab.min <= parts(b).min)
            for (side in listOf(parts(a), parts(b))) {
                assertTrue(ab.max < 0 || (side.max in 0..ab.max))
            }
            assertTrue(ab.likely in ab.min..(if (ab.max < 0) limit else ab.max))
        }
    }

    @Test
    fun exactPlusExactIsExactAndUnboundedAbsorbs() {
        val random = Random(99)
        repeat(1000) {
            val x = random.nextLong(0, 10_000)
            val y = random.nextLong(0, 10_000)
            assertEquals(WireSize.exact((x + y).bytes), WireSize.exact(x.bytes) + WireSize.exact(y.bytes))
            val open = WireSize.atLeast(x.bytes)
            val sum = parts(randomSize(random) + open)
            assertEquals(-1L, sum.max)
            assertEquals("atLeast", sum.form)
            assertEquals(-1L, parts(open + randomSize(random)).max)
        }
    }

    @Test
    fun overflowPast256MiBBecomesUnbounded() {
        val chunk = WireSize.exact(100.MiB)
        // each 100 MiB is exact; three of them sum to 300 MiB, past the field limit
        assertEquals("exact", parts(chunk).form)
        assertEquals(-1L, parts(chunk + chunk + chunk).max)
        assertEquals(limit, parts(chunk + chunk + chunk).min)
        assertEquals(-1L, parts(WireSize.exact(1.MiB).repeated(0, 300)).max)
    }

    @Test
    fun isExactIsTrueOnlyForTheExactForm() {
        assertEquals(true, WireSize.exact(8.bytes).isExact)
        assertEquals(false, WireSize.atMost(8.bytes).isExact)
        assertEquals(false, WireSize.atLeast(0.bytes).isExact)
        assertEquals(false, WireSize.between(1.bytes, 8.bytes).isExact)
        assertEquals(true, WireSize.between(8.bytes, 8.bytes).isExact)
        assertEquals(-1L, assertFailsWith<NegativeByteCountException> { WireSize.exact((-1).bytes) }.count)
    }

    @Test
    fun toStringNamesTheForm() {
        assertEquals("WireSize.exact(312 B)", WireSize.exact(312.bytes).toString())
        assertEquals("WireSize.atLeast(1 KiB, likely=1 KiB)", WireSize.atLeast(1.KiB).toString())
        assertEquals("WireSize.atMost(1 KiB, likely=1 KiB)", WireSize.atMost(1.KiB).toString())
        assertEquals("WireSize.between(1 KiB, 2 KiB, likely=2 KiB)", WireSize.between(1.KiB, 2.KiB).toString())
    }
}
