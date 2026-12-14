package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.codec.encodeToSegments
import com.ditchoom.buffer.readString
import com.ditchoom.buffer.writeString
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

@Serializable
data class Order(
    val id: Long,
    val customer: String,
    val tags: List<String> = emptyList(),
    val total: Double = 0.0,
)

@Serializable
data class Positive(
    val n: Int,
) {
    init {
        require(n > 0) { "n must be positive: $n" }
    }
}

class KotlinxCodecTest {
    private val strict = Json.codec<Order>()
    private val lenient = Json { ignoreUnknownKeys = true }.codec<Order>()
    private val small = Order(7, "ada", listOf("a", "b"), 12.5)

    private fun bufferOf(text: String): PlatformBuffer {
        val size = text.encodeToByteArray().size
        val buffer = BufferFactory.Default.allocate(size.bytes)
        buffer.writeString(text)
        buffer.resetForRead()
        return buffer
    }

    private fun textOf(buffer: PlatformBuffer): String = buffer.readString(buffer.remaining())

    @Test
    fun roundTripsAndWritesTheJsonTheFormatWrites() {
        val encoded = strict.encodeToPlatformBuffer(small)
        assertEquals(Json.encodeToString(Order.serializer(), small), textOf(encoded).also { encoded.position(0) })
        assertEquals(small, strict.decode(encoded, DecodeContext.Empty))
        assertEquals(0, encoded.remaining(), "decode consumes the whole bounded document")
    }

    @Test
    fun encodeWritesIntoTheCallersBufferAtItsPosition() {
        val buffer = BufferFactory.Default.allocate(256.bytes)
        buffer.writeString("HDR:")
        strict.encode(buffer, small, EncodeContext.Empty)
        buffer.resetForRead()
        assertEquals("HDR:" + Json.encodeToString(Order.serializer(), small), textOf(buffer))
    }

    @Test
    fun anUnknownSizeDocumentOfAnySizeEncodesOnceIntoAnExactBuffer() {
        for (count in listOf(1, 100, 10_000)) {
            val big = Order(1, "x".repeat(count), List(count / 10) { "tag-$it" })
            val encoded = strict.encodeToPlatformBuffer(big)
            assertEquals(Json.encodeToString(Order.serializer(), big).encodeToByteArray().size, encoded.capacity)
            assertEquals(big, strict.decode(encoded, DecodeContext.Empty))
        }
    }

    @Test
    fun theChainFormHoldsTheSameBytes() {
        val big = Order(1, "x".repeat(30_000), List(100) { "tag-$it" })
        val flat = strict.encodeToPlatformBuffer(big)
        val segments = strict.encodeToSegments(big)
        try {
            assertEquals(flat.remaining().toLong(), segments.size.inWholeBytes)
            var runBytes = 0L
            val joined = BufferFactory.Default.allocate(flat.remaining().bytes)
            segments.forEachRun {
                runBytes += it.remaining()
                joined.write(it)
            }
            assertEquals(segments.size.inWholeBytes, runBytes)
            joined.resetForRead()
            assertEquals(big, strict.decode(joined, DecodeContext.Empty))
        } finally {
            segments.close()
        }
    }

    @Test
    fun overflowIsTheBuffersExceptionNotAnEncodeFailure() {
        val tiny = BufferFactory.Default.allocate(8.bytes)
        assertFailsWith<BufferOverflowException> { strict.encode(tiny, small, EncodeContext.Empty) }
    }

    @Test
    fun malformedJsonIsATypedDecodeFailure() {
        val failure =
            assertFailsWith<KotlinxDecodeException> {
                strict.decode(bufferOf("""{"id":1,"customer":"x","tags":[}"""), DecodeContext.Empty)
            }
        assertTrue(failure is DecodeException)
        assertEquals(Order.serializer().descriptor.serialName, failure.serialName)
        assertEquals(0, failure.bufferPosition)
        assertTrue(failure.cause is kotlinx.serialization.SerializationException)
    }

    @Test
    fun wrongTypeMissingKeyTruncationAndTrailingGarbageAreDecodeFailures() {
        for (text in listOf(
            """{"id":"one","customer":"x"}""",
            """{"customer":"x"}""",
            """{"id":1,"customer":"x"""",
            """{"id":1,"customer":"x"} trailing""",
            "",
        )) {
            assertFailsWith<KotlinxDecodeException>(text) { strict.decode(bufferOf(text), DecodeContext.Empty) }
        }
    }

    @Test
    fun aConstructorRejectingTheValuesIsADecodeFailure() {
        assertFailsWith<KotlinxDecodeException> {
            Json.codec<Positive>().decode(bufferOf("""{"n":-1}"""), DecodeContext.Empty)
        }
    }

    @Test
    fun unknownKeysFollowTheJsonConfiguration() {
        val text = """{"id":1,"customer":"x","extra":{"deep":[1,2,3]}}"""
        assertFailsWith<KotlinxDecodeException> { strict.decode(bufferOf(text), DecodeContext.Empty) }
        assertEquals(Order(1, "x"), lenient.decode(bufferOf(text), DecodeContext.Empty))
    }

    @Test
    fun nonFiniteDoubleIsATypedEncodeFailure() {
        val failure =
            assertFailsWith<KotlinxEncodeException> {
                strict.encodeToPlatformBuffer(Order(1, "x", total = Double.NaN))
            }
        assertTrue(failure is EncodeException)
    }

    @Test
    fun largePayloadRoundTripsAcrossManySegments() {
        val big = Order(Long.MAX_VALUE, "c".repeat(200_000), List(5_000) { "tag-number-$it" }, -1.5e300)
        val encoded = strict.encodeToPlatformBuffer(big)
        assertTrue(encoded.remaining() > 250_000)
        assertEquals(big, strict.decode(encoded, DecodeContext.Empty))
    }

    @Test
    fun multiByteTextSurvivesEverySegmentAlignment() {
        // kotlinx-io segments are 8 KiB: shifting by 0..7 ASCII bytes puts each 2-, 3- and 4-byte
        // sequence on every side of a segment edge at some padding.
        val unit = "é世😀ü界🎉"
        for (padding in 0..7) {
            val order = Order(1, "p".repeat(padding) + unit.repeat(4_000), listOf(unit.repeat(2_500)))
            val encoded = strict.encodeToPlatformBuffer(order)
            assertEquals(order, strict.decode(encoded, DecodeContext.Empty), "padding $padding")
        }
    }

    @Test
    fun multiByteTextDecodesFromABufferPositionedPastAHeader() {
        val buffer = bufferOf("HDR" + Json.encodeToString(Order.serializer(), Order(1, "世界😀")))
        buffer.position(3)
        assertEquals(Order(1, "世界😀"), strict.decode(buffer, DecodeContext.Empty))
    }
}
