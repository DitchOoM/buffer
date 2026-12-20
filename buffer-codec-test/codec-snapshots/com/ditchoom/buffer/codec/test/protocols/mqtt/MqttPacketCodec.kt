package com.ditchoom.buffer.codec.test.protocols.mqtt

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.Payload
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public class MqttPacketCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : FrameDetector {
  private val publishCodec: MqttPacketPublishCodec<P> = MqttPacketPublishCodec(payloadCodec)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 14

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 1
    1 -> 2
    2 -> 3
    3 -> 4
    4 -> 5
    5 -> 6
    6 -> 7
    7 -> 8
    8 -> 9
    9 -> 10
    10 -> 11
    11 -> 12
    12 -> 13
    13 -> 14
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = MqttFixedHeader((firstByte and 0xFF).toUByte()).packetType

  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttPacket<P> {
    val discriminatorPosition = buffer.position()
    val __discriminator = MqttFixedHeaderCodec.decode(buffer, context)
    val __dispatchValue = __discriminator.packetType
    return when (__dispatchValue) {
      1 -> MqttPacketConnectCodec.decodeAfterHeader(buffer, __discriminator, context)
      2 -> MqttPacketConnAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      3 -> publishCodec.decodeAfterHeader(buffer, __discriminator, context)
      4 -> MqttPacketPubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      5 -> MqttPacketPubRecCodec.decodeAfterHeader(buffer, __discriminator, context)
      6 -> MqttPacketPubRelCodec.decodeAfterHeader(buffer, __discriminator, context)
      7 -> MqttPacketPubCompCodec.decodeAfterHeader(buffer, __discriminator, context)
      8 -> MqttPacketSubscribeCodec.decodeAfterHeader(buffer, __discriminator, context)
      9 -> MqttPacketSubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      10 -> MqttPacketUnsubscribeCodec.decodeAfterHeader(buffer, __discriminator, context)
      11 -> MqttPacketUnsubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      12 -> MqttPacketPingReqCodec.decodeAfterHeader(buffer, __discriminator, context)
      13 -> MqttPacketPingRespCodec.decodeAfterHeader(buffer, __discriminator, context)
      14 -> MqttPacketDisconnectCodec.decodeAfterHeader(buffer, __discriminator, context)
      else -> {
        buffer.position(discriminatorPosition)
        throw DecodeException(fieldPath = "MqttPacket.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14}", actual = """${__dispatchValue}""")
      }
    }
  }

  public fun encode(
    `value`: MqttPacket<P>,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer {
    @Suppress("UNCHECKED_CAST")
    return when (value) {
      is MqttPacket.Connect -> MqttPacketConnectCodec.encode(value, context, factory)
      is MqttPacket.ConnAck -> MqttPacketConnAckCodec.encode(value, context, factory)
      is MqttPacket.Publish<*> -> publishCodec.encode(value as MqttPacket.Publish<P>, context, factory)
      is MqttPacket.PubAck -> MqttPacketPubAckCodec.encode(value, context, factory)
      is MqttPacket.PubRec -> MqttPacketPubRecCodec.encode(value, context, factory)
      is MqttPacket.PubRel -> MqttPacketPubRelCodec.encode(value, context, factory)
      is MqttPacket.PubComp -> MqttPacketPubCompCodec.encode(value, context, factory)
      is MqttPacket.Subscribe -> MqttPacketSubscribeCodec.encode(value, context, factory)
      is MqttPacket.SubAck -> MqttPacketSubAckCodec.encode(value, context, factory)
      is MqttPacket.Unsubscribe -> MqttPacketUnsubscribeCodec.encode(value, context, factory)
      is MqttPacket.UnsubAck -> MqttPacketUnsubAckCodec.encode(value, context, factory)
      is MqttPacket.PingReq -> MqttPacketPingReqCodec.encode(value, context, factory)
      is MqttPacket.PingResp -> MqttPacketPingRespCodec.encode(value, context, factory)
      is MqttPacket.Disconnect -> MqttPacketDisconnectCodec.encode(value, context, factory)
    }
  }

  /**
   * Writes [value]'s frame at [buffer]'s position, in place, through its variant's `encodeInto`.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttPacket<P>,
    context: EncodeContext,
  ) {
    @Suppress("UNCHECKED_CAST")
    when (value) {
      is MqttPacket.Connect -> MqttPacketConnectCodec.encodeInto(buffer, value, context)
      is MqttPacket.ConnAck -> MqttPacketConnAckCodec.encodeInto(buffer, value, context)
      is MqttPacket.Publish<*> -> publishCodec.encodeInto(buffer, value as MqttPacket.Publish<P>, context)
      is MqttPacket.PubAck -> MqttPacketPubAckCodec.encodeInto(buffer, value, context)
      is MqttPacket.PubRec -> MqttPacketPubRecCodec.encodeInto(buffer, value, context)
      is MqttPacket.PubRel -> MqttPacketPubRelCodec.encodeInto(buffer, value, context)
      is MqttPacket.PubComp -> MqttPacketPubCompCodec.encodeInto(buffer, value, context)
      is MqttPacket.Subscribe -> MqttPacketSubscribeCodec.encodeInto(buffer, value, context)
      is MqttPacket.SubAck -> MqttPacketSubAckCodec.encodeInto(buffer, value, context)
      is MqttPacket.Unsubscribe -> MqttPacketUnsubscribeCodec.encodeInto(buffer, value, context)
      is MqttPacket.UnsubAck -> MqttPacketUnsubAckCodec.encodeInto(buffer, value, context)
      is MqttPacket.PingReq -> MqttPacketPingReqCodec.encodeInto(buffer, value, context)
      is MqttPacket.PingResp -> MqttPacketPingRespCodec.encodeInto(buffer, value, context)
      is MqttPacket.Disconnect -> MqttPacketDisconnectCodec.encodeInto(buffer, value, context)
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Companion.frameSize(stream, baseOffset)

  public companion object : FrameDetector {
    public fun <P : Payload> decodeAggregating(
      buffer: ReadBuffer,
      context: DecodeContext,
      onPublish: (MqttPacketPublishCodec.Partial<P>) -> MqttPacket.Publish<P> = { _ -> throw DecodeException(fieldPath = "MqttPacket.Publish.handler", bufferPosition = -1, expected = "consumer-supplied Publish handler", actual = "no handler supplied") },
    ): MqttPacket<P> {
      val discriminatorPosition = buffer.position()
      val __discriminator = MqttFixedHeaderCodec.decode(buffer, context)
      buffer.position(discriminatorPosition)
      val __dispatchValue = __discriminator.packetType
      return when (__dispatchValue) {
        1 -> MqttPacketConnectCodec.decode(buffer, context)
        2 -> MqttPacketConnAckCodec.decode(buffer, context)
        3 -> onPublish(MqttPacketPublishCodec.partial<P>(buffer, context))
        4 -> MqttPacketPubAckCodec.decode(buffer, context)
        5 -> MqttPacketPubRecCodec.decode(buffer, context)
        6 -> MqttPacketPubRelCodec.decode(buffer, context)
        7 -> MqttPacketPubCompCodec.decode(buffer, context)
        8 -> MqttPacketSubscribeCodec.decode(buffer, context)
        9 -> MqttPacketSubAckCodec.decode(buffer, context)
        10 -> MqttPacketUnsubscribeCodec.decode(buffer, context)
        11 -> MqttPacketUnsubAckCodec.decode(buffer, context)
        12 -> MqttPacketPingReqCodec.decode(buffer, context)
        13 -> MqttPacketPingRespCodec.decode(buffer, context)
        14 -> MqttPacketDisconnectCodec.decode(buffer, context)
        else -> {
          throw DecodeException(fieldPath = "MqttPacket.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14}", actual = """${__dispatchValue}""")
        }
      }
    }

    override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
  }
}
