package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.BufferUnderflowException
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Auth
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Connect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Disconnect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubAckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5SubAck
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Subscribe
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttDecodeException
import com.ditchoom.buffer.codec.wire.FixedHeader
import com.ditchoom.buffer.codec.wire.WireText
import com.ditchoom.buffer.codec.wire.lend
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * A frame at the front of a pooled chunk, its limit at the frame's end: whatever lengths the frame states, a generated codec answers
 * with bytes of the frame or refuses it.
 */
class WireLengthOnPooledChunkTest {
    private val pool = BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 1, defaultBufferSize = CHUNK.bytes)

    @Test
    fun everyByteOfEveryFrameSetToEveryValue() {
        for (seed in SEEDS) {
            val frame = parse(seed)
            assertTrue(decodes(frame), "the unchanged frame $seed decodes")
            for (at in 1 until frame.size) {
                for (value in 0..255) {
                    if (value == BEHIND) continue
                    decodes(frame.copyOf().also { it[at] = value })
                }
            }
        }
    }

    @Test
    fun everyLengthOfTwoBytesSetToTheEdges() {
        for (seed in SEEDS) {
            val frame = parse(seed)
            for (at in 1 until frame.size - 1) {
                for (value in listOf(frame.size - at - 2, frame.size - at - 1, frame.size, CHUNK - at, 0x7FFF, 0x8000, 0xFFFF)) {
                    decodes(
                        frame.copyOf().also {
                            it[at] = value ushr 8 and 0xFF
                            it[at + 1] = value and 0xFF
                        },
                    )
                }
            }
        }
    }

    @Test
    fun aFrameCutShortIsRefusedAtEveryLength() {
        for (seed in SEEDS) {
            val frame = parse(seed)
            for (length in 2 until frame.size) {
                onChunk(frame, length) { input ->
                    val header = FixedHeader.of(frame[0], frame.size - 2)
                    assertFailsWith<MqttDecodeException>("$seed cut to $length") { values(input, header) }
                }
            }
        }
    }

    @Test
    fun aRangePastTheLimitIsNeitherLentNorCopied() {
        val frame = parse("30 08 00 03 61 2f 62 00 68 69")
        for ((offset, length) in listOf(
            0 to 11,
            10 to 1,
            9 to 2,
            0 to CHUNK,
            11 to 0,
            -1 to 1,
            1 to -1,
            1 to Int.MAX_VALUE,
            Int.MAX_VALUE to 1,
        )) {
            onChunk(frame, frame.size) { input ->
                assertFailsWith<BufferUnderflowException>("lend $offset+$length") { lend(input, offset, length) { all(it) } }
                assertEquals(0 to frame.size, input.position() to input.limit(), "after lend $offset+$length")
                assertFailsWith<BufferUnderflowException>("copy $offset+$length") { WireText.copy(input, offset, length) }
                assertEquals(0 to frame.size, input.position() to input.limit(), "after copy $offset+$length")
            }
        }
    }

    /** Whether [frame] decodes; its values are bytes of the frame either way. */
    private fun decodes(frame: IntArray): Boolean =
        onChunk(frame, frame.size) { input ->
            val read =
                try {
                    val header = Mqtt5Frames.peek(input, CHUNK).fold({ it }, { return@onChunk false })
                    values(input, header)
                } catch (_: MqttDecodeException) {
                    return@onChunk false
                }
            assertTrue(BEHIND !in read, "not only bytes of the frame in ${frame.joinToString(" ") { it.toString(16) }}")
            assertEquals(0 to frame.size, input.position() to input.limit())
            true
        }

    /** Every byte the generated code hands out for the frame at [input]'s position. */
    private fun values(
        input: ReadBuffer,
        header: FixedHeader,
    ): List<Int> =
        when (header.typeNibble) {
            1 -> {
                val head = Mqtt5Connect.head(input, header)
                head.withClientId(input) { all(it) } + head.withWillTopic(input, { listOf() }) { all(it) } +
                    head.withWillPayload(input, { listOf() }) { all(it) } + head.withUsername(input, { listOf() }) { all(it) } +
                    head.withPassword(input, { listOf() }) { all(it) } + binary(head.password(input)) + binary(head.willPayload(input)) +
                    text(head.properties(input), head.willProperties(input), head.clientId(input), head.username(input)) +
                    binary(head.properties(input).authenticationData) + binary(head.willProperties(input).correlationData)
            }
            3 -> {
                val head = Mqtt5Publish.head(input, header)
                head.withTopic(input) { all(it) } + head.withPayload(input) { all(it) } +
                    text(head.topic(input), head.properties(input)) + binary(head.properties(input).correlationData)
            }
            4 -> {
                Mqtt5PubAckKind.PubAck.decode(input, header)
                text(Mqtt5PubAckKind.PubAck.properties(input, header))
            }
            8 -> {
                val head = Mqtt5Subscribe.head(input, header)
                val filters = ArrayList<Int>()
                head.forEachMqtt5Subscription(input) { entry -> filters += entry.withFilter(input) { all(it) } }
                filters + text(head.subscriptions(input), head.properties(input))
            }
            9 -> text(Mqtt5SubAck.decode(input, header))
            14 -> text(Mqtt5Disconnect.decode(input, header))
            15 -> Mqtt5Auth.decode(input, header).let { text(it) + binary(it.properties.authenticationData) }
            else -> listOf()
        }

    private fun text(vararg values: Any): List<Int> = values.flatMap { v -> v.toString().map { it.code } }

    private fun binary(value: BinaryProperty): List<Int> =
        when (value) {
            is BinaryProperty.Present -> all(value.bytes)
            BinaryProperty.Absent -> listOf()
        }

    private fun all(bytes: ReadBuffer): List<Int> = (bytes.position() until bytes.limit()).map { bytes[it].toInt() and 0xFF }

    private fun parse(hex: String): IntArray = hex.split(' ').map { it.toInt(16) }.toIntArray()

    private inline fun <R> onChunk(
        frame: IntArray,
        length: Int,
        block: (ReadBuffer) -> R,
    ): R {
        val chunk = pool.acquire(CHUNK.bytes) as PlatformBuffer
        try {
            for (i in 0 until chunk.capacity) chunk[i] = (if (i < length) frame[i] else BEHIND).toByte()
            chunk.position(0)
            chunk.setLimit(length)
            return block(chunk)
        } finally {
            pool.release(chunk)
        }
    }

    private companion object {
        const val CHUNK = 1024

        /** A byte no frame holds and no `toString` of a value prints. */
        const val BEHIND = 0x5E

        val SEEDS =
            listOf(
                "10 19 00 04 4d 51 54 54 05 c2 00 0a 05 11 00 00 00 0a 00 01 63 00 01 75 00 01 70",
                "10 23 00 04 4d 51 54 54 05 c6 00 0a 00 00 01 63 07 09 00 04 61 62 63 64 00 01 74 00 02 70 71 00 01 75 00 01 70",
                "30 08 00 03 61 2f 62 00 68 69",
                "30 0f 00 01 61 07 09 00 02 61 62 0b 01 01 02 68 69",
                "40 0c 00 01 00 08 26 00 01 61 00 02 62 63",
                "82 0a 00 0a 03 0b 80 01 00 01 61 2d",
                "90 04 00 0a 00 01",
                "e0 07 00 05 1f 00 02 61 62",
                "f0 0a 18 08 15 00 01 4d 16 00 01 64",
            )
    }
}
