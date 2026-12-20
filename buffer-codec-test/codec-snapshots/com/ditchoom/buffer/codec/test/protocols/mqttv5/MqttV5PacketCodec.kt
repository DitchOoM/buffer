package com.ditchoom.buffer.codec.test.protocols.mqttv5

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
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeader
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttFixedHeaderCodec
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.stream.StreamProcessor
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public class MqttV5PacketCodec<P : Payload>(
  private val payloadCodec: Codec<P>,
) : FrameDetector {
  private val publishCodec: MqttV5PacketPublishCodec<P> = MqttV5PacketPublishCodec(payloadCodec)

  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 15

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
    14 -> 15
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = MqttFixedHeader((firstByte and 0xFF).toUByte()).packetType

  public fun decode(buffer: ReadBuffer, context: DecodeContext): MqttV5Packet<P> {
    val discriminatorPosition = buffer.position()
    val __discriminator = MqttFixedHeaderCodec.decode(buffer, context)
    val __dispatchValue = __discriminator.packetType
    return when (__dispatchValue) {
      1 -> MqttV5PacketConnectCodec.decodeAfterHeader(buffer, __discriminator, context)
      2 -> MqttV5PacketConnAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      3 -> publishCodec.decodeAfterHeader(buffer, __discriminator, context)
      4 -> MqttV5PacketPubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      5 -> MqttV5PacketPubRecCodec.decodeAfterHeader(buffer, __discriminator, context)
      6 -> MqttV5PacketPubRelCodec.decodeAfterHeader(buffer, __discriminator, context)
      7 -> MqttV5PacketPubCompCodec.decodeAfterHeader(buffer, __discriminator, context)
      8 -> MqttV5PacketSubscribeCodec.decodeAfterHeader(buffer, __discriminator, context)
      9 -> MqttV5PacketSubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      10 -> MqttV5PacketUnsubscribeCodec.decodeAfterHeader(buffer, __discriminator, context)
      11 -> MqttV5PacketUnsubAckCodec.decodeAfterHeader(buffer, __discriminator, context)
      12 -> MqttV5PacketPingReqCodec.decodeAfterHeader(buffer, __discriminator, context)
      13 -> MqttV5PacketPingRespCodec.decodeAfterHeader(buffer, __discriminator, context)
      14 -> MqttV5PacketDisconnectCodec.decodeAfterHeader(buffer, __discriminator, context)
      15 -> MqttV5PacketAuthCodec.decodeAfterHeader(buffer, __discriminator, context)
      else -> {
        buffer.position(discriminatorPosition)
        throw DecodeException(fieldPath = "MqttV5Packet.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}", actual = """${__dispatchValue}""")
      }
    }
  }

  public fun encode(
    `value`: MqttV5Packet<P>,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer {
    @Suppress("UNCHECKED_CAST")
    return when (value) {
      is MqttV5Packet.Connect -> MqttV5PacketConnectCodec.encode(value, context, factory)
      is MqttV5Packet.ConnAck -> MqttV5PacketConnAckCodec.encode(value, context, factory)
      is MqttV5Packet.Publish<*> -> publishCodec.encode(value as MqttV5Packet.Publish<P>, context, factory)
      is MqttV5Packet.PubAck -> MqttV5PacketPubAckCodec.encode(value, context, factory)
      is MqttV5Packet.PubRec -> MqttV5PacketPubRecCodec.encode(value, context, factory)
      is MqttV5Packet.PubRel -> MqttV5PacketPubRelCodec.encode(value, context, factory)
      is MqttV5Packet.PubComp -> MqttV5PacketPubCompCodec.encode(value, context, factory)
      is MqttV5Packet.Subscribe -> MqttV5PacketSubscribeCodec.encode(value, context, factory)
      is MqttV5Packet.SubAck -> MqttV5PacketSubAckCodec.encode(value, context, factory)
      is MqttV5Packet.Unsubscribe -> MqttV5PacketUnsubscribeCodec.encode(value, context, factory)
      is MqttV5Packet.UnsubAck -> MqttV5PacketUnsubAckCodec.encode(value, context, factory)
      is MqttV5Packet.PingReq -> MqttV5PacketPingReqCodec.encode(value, context, factory)
      is MqttV5Packet.PingResp -> MqttV5PacketPingRespCodec.encode(value, context, factory)
      is MqttV5Packet.Disconnect -> MqttV5PacketDisconnectCodec.encode(value, context, factory)
      is MqttV5Packet.Auth -> MqttV5PacketAuthCodec.encode(value, context, factory)
    }
  }

  /**
   * Writes [value]'s frame at [buffer]'s position, in place, through its variant's `encodeInto`.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: MqttV5Packet<P>,
    context: EncodeContext,
  ) {
    @Suppress("UNCHECKED_CAST")
    when (value) {
      is MqttV5Packet.Connect -> MqttV5PacketConnectCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.ConnAck -> MqttV5PacketConnAckCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.Publish<*> -> publishCodec.encodeInto(buffer, value as MqttV5Packet.Publish<P>, context)
      is MqttV5Packet.PubAck -> MqttV5PacketPubAckCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.PubRec -> MqttV5PacketPubRecCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.PubRel -> MqttV5PacketPubRelCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.PubComp -> MqttV5PacketPubCompCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.Subscribe -> MqttV5PacketSubscribeCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.SubAck -> MqttV5PacketSubAckCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.Unsubscribe -> MqttV5PacketUnsubscribeCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.UnsubAck -> MqttV5PacketUnsubAckCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.PingReq -> MqttV5PacketPingReqCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.PingResp -> MqttV5PacketPingRespCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.Disconnect -> MqttV5PacketDisconnectCodec.encodeInto(buffer, value, context)
      is MqttV5Packet.Auth -> MqttV5PacketAuthCodec.encodeInto(buffer, value, context)
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = Companion.frameSize(stream, baseOffset)

  public companion object : FrameDetector {
    public fun <P : Payload> decodeAggregating(
      buffer: ReadBuffer,
      context: DecodeContext,
      onPublish: (MqttV5PacketPublishCodec.Partial<P>) -> MqttV5Packet.Publish<P> = { _ -> throw DecodeException(fieldPath = "MqttV5Packet.Publish.handler", bufferPosition = -1, expected = "consumer-supplied Publish handler", actual = "no handler supplied") },
    ): MqttV5Packet<P> {
      val discriminatorPosition = buffer.position()
      val __discriminator = MqttFixedHeaderCodec.decode(buffer, context)
      buffer.position(discriminatorPosition)
      val __dispatchValue = __discriminator.packetType
      return when (__dispatchValue) {
        1 -> MqttV5PacketConnectCodec.decode(buffer, context)
        2 -> MqttV5PacketConnAckCodec.decode(buffer, context)
        3 -> onPublish(MqttV5PacketPublishCodec.partial<P>(buffer, context))
        4 -> MqttV5PacketPubAckCodec.decode(buffer, context)
        5 -> MqttV5PacketPubRecCodec.decode(buffer, context)
        6 -> MqttV5PacketPubRelCodec.decode(buffer, context)
        7 -> MqttV5PacketPubCompCodec.decode(buffer, context)
        8 -> MqttV5PacketSubscribeCodec.decode(buffer, context)
        9 -> MqttV5PacketSubAckCodec.decode(buffer, context)
        10 -> MqttV5PacketUnsubscribeCodec.decode(buffer, context)
        11 -> MqttV5PacketUnsubAckCodec.decode(buffer, context)
        12 -> MqttV5PacketPingReqCodec.decode(buffer, context)
        13 -> MqttV5PacketPingRespCodec.decode(buffer, context)
        14 -> MqttV5PacketDisconnectCodec.decode(buffer, context)
        15 -> MqttV5PacketAuthCodec.decode(buffer, context)
        else -> {
          throw DecodeException(fieldPath = "MqttV5Packet.discriminator", bufferPosition = discriminatorPosition, expected = "one of {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15}", actual = """${__dispatchValue}""")
        }
      }
    }

    override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
  }
}
