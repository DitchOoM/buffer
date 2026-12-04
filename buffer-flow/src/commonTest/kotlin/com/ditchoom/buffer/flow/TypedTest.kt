package com.ditchoom.buffer.flow

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.WireSizeMismatchException
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.codec.test.protocols.simple.Command
import com.ditchoom.buffer.codec.test.protocols.simple.CommandCodec
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration

/** Encodes a [Command] to its on-wire bytes via the shared codec encode helper. */
private fun Command.encodedBytes(): ByteArray {
    val buffer = CommandCodec.encodeToPlatformBuffer(this)
    return try {
        buffer.copyToByteArray(buffer.remaining())
    } finally {
        buffer.freeNativeMemory()
    }
}

class TypedTest {
    private val mixed =
        listOf(
            Command.Ping(ts = 0x1122334455667788L),
            Command.Echo(msg = "hi"),
            Command.Ping(ts = 1L),
            Command.Echo(msg = "hello world"),
        )

    private suspend fun <T> TypedSource<T>.drain(): Pair<List<T>, ReadResult.End> {
        val got = mutableListOf<T>()
        val end = receiveEach { got += it }
        return got to end
    }

    @Test
    fun typedStreamRoundTripsMixedMessagesInOrder() =
        runTest {
            val (a, b) = memoryByteStreamPair()
            val sender = a.typed(CommandCodec)
            val receiver = b.typed(CommandCodec)

            mixed.forEach { sender.send(it) }
            val received = List(mixed.size) { (receiver.receive { it } as Received.Value).value }

            assertEquals(mixed, received)
        }

    @Test
    fun typedSourceReassemblesFrameSplitAcrossSingleByteReads() =
        runTest {
            // Deliver the whole run one byte per read so every frame boundary and length prefix lands mid-chunk.
            val stream = mixed.fold(ByteArray(0)) { acc, m -> acc + m.encodedBytes() }
            val inbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            for (byte in stream) {
                inbound.send(BufferFactory.Default.wrap(byteArrayOf(byte)))
            }
            inbound.close()

            val (received, end) = ChannelByteSource(inbound).typed(CommandCodec).drain()

            assertEquals(mixed, received)
            assertEquals(ReadResult.End.PeerFinished, end)
        }

    @Test
    fun aCleanEndIsAnsweredAfterTheLastMessageAndEveryTimeAfter() =
        runTest {
            val inbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            inbound.send(BufferFactory.Default.wrap(Command.Ping(ts = 7L).encodedBytes()))
            inbound.close()
            val source = ChannelByteSource(inbound).typed(CommandCodec)

            assertEquals(Received.Value(Command.Ping(ts = 7L)), source.receive { it })
            assertEquals(ReadResult.End.PeerFinished, source.receive { it })
            assertEquals(ReadResult.End.PeerFinished, source.receive { it })
        }

    @Test
    fun aResetReachesTheReceiverWithThePeersCode() =
        runTest {
            val resettingSource =
                object : ByteSource {
                    override val isOpen: Boolean = true
                    override val readPolicy: ReadPolicy = ReadPolicy.UntilClosed

                    override suspend fun read(deadline: Duration): ReadResult = ReadResult.End.PeerReset(ResetCode.Code(0x10cL))
                }

            val (received, end) = resettingSource.typed(CommandCodec).drain()

            assertEquals(emptyList(), received)
            assertEquals(ReadResult.End.PeerReset(ResetCode.Code(0x10cL)), end)
        }

    @Test
    fun theBlockRunsWhileTheMessagesBytesAreHeld() =
        runTest {
            val inbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            inbound.send(BufferFactory.Default.wrap(Command.Echo(msg = "scoped").encodedBytes()))
            inbound.close()

            val got = ChannelByteSource(inbound).typed(CommandCodec).receive { (it as Command.Echo).msg.length }

            assertEquals(Received.Value(6), got)
        }

    @Test
    fun typedSinkEncodesExactCodecBytesOntoTheWire() =
        runTest {
            val outbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            val sender = ChannelByteSink(outbound).typed(CommandCodec)

            val small = Command.Echo(msg = "on the wire")
            val grown = Command.Echo(msg = "x".repeat(5_000))
            sender.send(small)
            sender.send(grown)
            sender.send(small)
            outbound.close()

            val onWire =
                outbound.toList().fold(ByteArray(0)) { acc, buf ->
                    acc + buf.copyToByteArray(buf.remaining())
                }
            val expected = small.encodedBytes() + grown.encodedBytes() + small.encodedBytes()
            assertEquals(expected.toList(), onWire.toList())
        }

    @Test
    fun anExactEncoderThatWritesADifferentCountIsTheEncodersBug() =
        runTest {
            val outbound = Channel<ReadBuffer>(Channel.UNLIMITED)
            val sender = ChannelByteSink(outbound).typed(ShortWriter)

            val thrown = assertFailsWith<WireSizeMismatchException> { sender.send(Unit) }

            assertEquals(4, thrown.statedBytes)
            assertEquals(3, thrown.writtenBytes)
            assertTrue(outbound.isEmpty, "nothing reaches the sink")
        }
}

/** States `Exact(4)` and writes 3 bytes. */
private object ShortWriter : Codec<Unit> {
    override fun encode(
        buffer: WriteBuffer,
        value: Unit,
        context: EncodeContext,
    ) {
        repeat(3) { buffer.writeByte(0) }
    }

    override fun wireSize(
        value: Unit,
        context: EncodeContext,
    ): WireSize = WireSize.Exact(4)

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ) = Unit
}
