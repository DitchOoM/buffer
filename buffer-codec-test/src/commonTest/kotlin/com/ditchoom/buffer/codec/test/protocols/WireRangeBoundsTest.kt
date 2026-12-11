package com.ditchoom.buffer.codec.test.protocols

import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.codec.test.protocols.boundary.LpWrappedTail
import com.ditchoom.buffer.codec.test.protocols.boundary.LpWrappedTailCodec
import com.ditchoom.buffer.codec.test.protocols.boundary.WrappedLabel
import com.ditchoom.buffer.codec.test.protocols.count.CountFixedList
import com.ditchoom.buffer.codec.test.protocols.count.CountFixedListCodec
import com.ditchoom.buffer.codec.test.protocols.count.CountNamed
import com.ditchoom.buffer.codec.test.protocols.count.CountPoint
import com.ditchoom.buffer.codec.test.protocols.count.CountPointCodec
import com.ditchoom.buffer.codec.test.protocols.count.CountThenTrailer
import com.ditchoom.buffer.codec.test.protocols.count.CountThenTrailerCodec
import com.ditchoom.buffer.codec.test.protocols.count.CountVariableList
import com.ditchoom.buffer.codec.test.protocols.count.CountVariableListCodec
import com.ditchoom.buffer.codec.test.protocols.enums.Color
import com.ditchoom.buffer.codec.test.protocols.enums.Priority
import com.ditchoom.buffer.codec.test.protocols.enums.Style
import com.ditchoom.buffer.codec.test.protocols.enums.StyleCodec
import com.ditchoom.buffer.codec.test.protocols.simple.BytePrefixedString
import com.ditchoom.buffer.codec.test.protocols.simple.BytePrefixedStringCodec
import com.ditchoom.buffer.codec.test.protocols.simple.Command
import com.ditchoom.buffer.codec.test.protocols.simple.CommandCodec
import com.ditchoom.buffer.codec.test.protocols.simple.IntPrefixedString
import com.ditchoom.buffer.codec.test.protocols.simple.IntPrefixedStringCodec
import com.ditchoom.buffer.codec.test.protocols.simple.SimpleHeader
import com.ditchoom.buffer.codec.test.protocols.simple.SimpleHeaderCodec
import com.ditchoom.buffer.codec.test.protocols.simple.SmallFlags
import com.ditchoom.buffer.codec.test.protocols.simple.TwoStrings
import com.ditchoom.buffer.codec.test.protocols.simple.TwoStringsCodec
import com.ditchoom.buffer.codec.test.protocols.simple.WithFlagPayload
import com.ditchoom.buffer.codec.test.protocols.simple.WithFlagPayloadCodec
import com.ditchoom.buffer.codec.test.protocols.simple.WithOptional
import com.ditchoom.buffer.codec.test.protocols.simple.WithOptionalCodec
import com.ditchoom.buffer.codec.test.protocols.slice7c.RepeatedBlock
import com.ditchoom.buffer.codec.test.protocols.slice7c.RepeatedBlocks
import com.ditchoom.buffer.codec.test.protocols.slice7c.RepeatedBlocksCodec
import com.ditchoom.buffer.codec.test.protocols.valueclassstring.LpValueClassId
import com.ditchoom.buffer.codec.test.protocols.valueclassstring.LpValueClassIdCodec
import com.ditchoom.buffer.codec.test.protocols.valueclassstring.UserId
import com.ditchoom.buffer.codec.test.protocols.varintfield.VarintLengthFrame
import com.ditchoom.buffer.codec.test.protocols.varintfield.VarintLengthFrameCodec
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The generated size ranges are true: for a sample of generated codecs across every shape (fixed struct, enum,
 * sealed dispatch, strings behind each prefix width, optional fields, nested and counted lists, value-class strings,
 * a `@UseCodec` varint), random values are encoded and the bytes written lie inside the codec's static range and
 * inside the range it reports for that value, equal to it when the range is exact.
 */
class WireRangeBoundsTest {
    private val random = Random(0x5EED)

    @Test
    fun fixedStructIsExactAndEveryValueMatches() =
        check(CountPointCodec, "fixed struct", exact = true) {
            CountPoint(x = random.nextInt(65_536).toUShort(), y = random.nextInt(256).toUByte())
        }

    @Test
    fun enumFieldsReportTheirVarintWidth() =
        check(StyleCodec, "enums") {
            Style(Color.entries.random(random), Priority.entries.random(random), random.nextInt(256).toUByte())
        }

    @Test
    fun sealedDispatchIsTheUnionOfItsVariants() =
        check(CommandCodec, "sealed") {
            if (random.nextBoolean()) Command.Ping(random.nextLong()) else Command.Echo(text(random.nextInt(0, 60)))
        }

    @Test
    fun bytePrefixedStringIsBoundedBy255() = check(BytePrefixedStringCodec, "u8 string") { BytePrefixedString(text(random.nextInt(0, 80))) }

    @Test
    fun intPrefixedStringHasNoMaximum() {
        check(IntPrefixedStringCodec, "i32 string") { IntPrefixedString(text(random.nextInt(0, 80))) }
        // A 4-byte prefix counts past what a size can hold, so the range has a minimum and no maximum.
        assertTrue(
            IntPrefixedStringCodec.wireSize.fold(exact = { false }, atLeast = {
                _,
                _,
                ->
                true
            }, atMost = { _, _ -> false }, between = { _, _, _ -> false }),
        )
    }

    @Test
    fun simpleHeaderIsFixedPlusStringWithinItsRange() =
        check(SimpleHeaderCodec, "int plus string") { SimpleHeader(random.nextInt(), text(random.nextInt(0, 60))) }

    @Test
    fun twoStringsSumTheirRanges() =
        check(TwoStringsCodec, "two strings") {
            TwoStrings(text(random.nextInt(0, 40)), text(random.nextInt(0, 40)))
        }

    @Test
    fun optionalFieldIsExactZeroOrItsWidth() =
        check(WithOptionalCodec, "optional scalar") {
            val present = random.nextBoolean()
            WithOptional(present, if (present) random.nextInt() else null)
        }

    @Test
    fun optionalStringFollowsItsFlag() =
        check(WithFlagPayloadCodec, "optional string") {
            val present = random.nextBoolean()
            WithFlagPayload(if (present) SmallFlags.WANT else SmallFlags.NONE, if (present) text(random.nextInt(0, 30)) else null)
        }

    @Test
    fun countedListOfFixedElementsIsExactPerValue() {
        check(CountFixedListCodec, "counted fixed list") {
            CountFixedList(random.nextInt(256).toUByte(), List(random.nextInt(0, 12)) { point() })
        }
        val three = CountFixedList(1u, List(3) { point() })
        assertTrue(CountFixedListCodec.wireSize(three, EncodeContext.Empty).isExact)
    }

    @Test
    fun countedListOfVariableElementsStaysInsideTheRange() =
        check(CountVariableListCodec, "counted variable list") {
            CountVariableList(List(random.nextInt(0, 6)) { CountNamed(text(random.nextInt(0, 20))) })
        }

    @Test
    fun countedListBeforeAFixedTrailerCountsTheTrailer() =
        check(
            CountThenTrailerCodec,
            "list then trailer",
        ) { CountThenTrailer(List(random.nextInt(0, 9)) { point() }, random.nextInt().toUInt()) }

    @Test
    fun remainingBytesListIsTheElementRangeTimesItsSize() =
        check(RepeatedBlocksCodec, "remaining list") {
            RepeatedBlocks(
                random.nextInt(65_536).toUShort(),
                List(random.nextInt(0, 10)) { RepeatedBlock(random.nextInt(65_536).toUShort(), 1u) },
            )
        }

    @Test
    fun lengthPrefixedNestedMessageAddsItsPrefix() =
        check(
            LpWrappedTailCodec,
            "prefixed nested message",
        ) { LpWrappedTail(random.nextInt().toByte(), WrappedLabel(text(random.nextInt(0, 40)))) }

    @Test
    fun valueClassStringIsSizedByItsText() =
        check(LpValueClassIdCodec, "value class string") {
            LpValueClassId(UserId(text(random.nextInt(0, 40))))
        }

    @Test
    fun useCodecVarintFieldFollowsItsCodecRange() =
        check(VarintLengthFrameCodec, "@UseCodec varint") {
            VarintLengthFrame(random.nextLong().toULong() shr random.nextInt(2, 64), random.nextInt(256).toUByte())
        }

    private fun point() = CountPoint(random.nextInt(65_536).toUShort(), random.nextInt(256).toUByte())

    /** ASCII mostly, with two-byte, three-byte and surrogate-pair characters mixed in; the pairs are built from char codes. */
    private fun text(length: Int): String =
        buildString {
            while (this.length < length) {
                when (random.nextInt(8)) {
                    0 -> append('é')
                    1 -> append('€')
                    2 -> if (this.length + 2 <= length) append(Char(0xD83D)).append(Char(0xDE00)) else append('x')
                    else -> append(('a'.code + random.nextInt(26)).toChar())
                }
            }
        }

    private fun <T> check(
        codec: Codec<T>,
        shape: String,
        exact: Boolean = false,
        samples: Int = 200,
        next: () -> T,
    ) {
        val range = codec.wireSize
        if (exact) assertTrue(range.isExact, "$shape: expected an exact static range, got $range")
        repeat(samples) {
            val value = next()
            val buffer = codec.encodeToPlatformBuffer(value)
            val written = buffer.remaining().toLong()
            buffer.freeNativeMemory()
            if (!fits(range, written)) fail("$shape: $value encoded to $written bytes, outside the static range $range")
            val forValue = codec.wireSize(value, EncodeContext.Empty)
            if (!fits(forValue, written)) fail("$shape: $value encoded to $written bytes, outside its own range $forValue")
            if (forValue.isExact) assertEquals(forValue.min.inWholeBytes, written, "$shape: $value exact range disagrees")
            if (range.isExact) assertEquals(range.min.inWholeBytes, written, "$shape: $value static exact range disagrees")
        }
    }

    private fun fits(
        range: WireSize,
        bytes: Long,
    ): Boolean =
        range.fold(
            exact = { bytes == it.inWholeBytes },
            atLeast = { min, _ -> bytes >= min.inWholeBytes },
            atMost = { max, _ -> bytes <= max.inWholeBytes },
            between = { min, max, _ -> bytes >= min.inWholeBytes && bytes <= max.inWholeBytes },
        )

    private fun fail(message: String): Nothing = throw AssertionError(message)
}
