package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.codec.annotations.LengthPrefix
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.annotations.RemainingBytes
import com.ditchoom.buffer.codec.annotations.When
import com.ditchoom.buffer.codec.annotations.WireBytes
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.ConnectReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.KeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketType
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionPresent
import com.ditchoom.buffer.codec.test.lent.mqtt.SubAckReturnCode
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.WireField
import com.ditchoom.buffer.codec.wire.CarriedBy
import com.ditchoom.buffer.codec.wire.Check
import com.ditchoom.buffer.codec.wire.Field
import com.ditchoom.buffer.codec.wire.FlagBits
import com.ditchoom.buffer.codec.wire.Frame
import com.ditchoom.buffer.codec.wire.Kinds
import com.ditchoom.buffer.codec.wire.Lent
import com.ditchoom.buffer.codec.wire.LentBytes
import com.ditchoom.buffer.codec.wire.LentText
import com.ditchoom.buffer.codec.wire.NonZero
import com.ditchoom.buffer.codec.wire.Packet
import com.ditchoom.buffer.codec.wire.Shape
import com.ditchoom.buffer.codec.wire.Text

/*
 * Every MQTT 3.1.1 packet as lent schemas, against the hand-written `Mqtt311*` oracle: no
 * properties, a CONNACK of two bytes, and AUTH (type 15) reserved.
 */

@Frame(
    name = "Mqtt311Frames",
    messages = PacketType::class,
    fields = WireField::class,
    failures = Mqtt311Failures::class,
    encodeFailures = MqttEncodeFailures::class,
    lengthField = "RemainingLength",
)
internal interface Mqtt311Wire

@Packet(of = Mqtt311Wire::class, type = 1, name = "Mqtt311Connect", message = "Connect", head = "Mqtt311ConnectHead")
@Check(Connect311WillTopic::class)
internal interface Mqtt311ConnectWire {
    @WireBytes(2)
    @Field("ProtocolName")
    val protocolNameLength: ProtocolNameLength

    @WireBytes(4)
    @Field("ProtocolName")
    val protocolName: ProtocolName

    @WireBytes(1)
    @Field("ProtocolLevel")
    val level: ProtocolLevel311

    @WireBytes(1)
    @Field("ConnectFlags")
    val flags: Connect311Flags

    @WireBytes(2)
    @Field("KeepAlive")
    val keepAlive: KeepAlive

    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("ClientId")
    val clientId: LentText

    @When("flags.hasWill")
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000", forbids = "+#")
    @Field("WillTopic")
    val willTopic: TextProperty

    @When("flags.hasWill")
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Field("WillPayload")
    val willPayload: BinaryProperty

    @When("flags.hasUsername")
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("Username")
    val username: TextProperty

    @When("flags.hasPassword")
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Field("Password")
    val password: BinaryProperty
}

@Packet(of = Mqtt311Wire::class, type = 2, name = "Mqtt311ConnAck", message = "ConnAck", shape = Shape.Owned)
@Check(ConnAck311SessionPresent::class)
internal interface Mqtt311ConnAckWire {
    @WireBytes(1)
    @Field("ConnAckFlags")
    val sessionPresent: SessionPresent

    @WireBytes(1)
    @Field("ReasonCode")
    val returnCode: ConnectReturnCode
}

@Packet(of = Mqtt311Wire::class, type = 3, name = "Mqtt311Publish", message = "Publish", head = "Mqtt311PublishHead")
@Check(Publish311TopicPresent::class)
internal interface Mqtt311PublishWire {
    @FlagBits(from = 1, width = 3)
    val delivery: Delivery

    @FlagBits(from = 0, width = 1)
    val retain: Retain

    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000", forbids = "+#")
    @Field("TopicName")
    val topic: LentText

    @CarriedBy("delivery")
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @RemainingBytes
    @Lent
    val payload: LentBytes
}

@Packet(of = Mqtt311Wire::class, type = 4, name = "PubAck", message = "PubAck")
@Packet(of = Mqtt311Wire::class, type = 5, name = "PubRec", message = "PubRec")
@Packet(of = Mqtt311Wire::class, type = 6, name = "PubRel", message = "PubRel", flags = 2)
@Packet(of = Mqtt311Wire::class, type = 7, name = "PubComp", message = "PubComp")
@Packet(of = Mqtt311Wire::class, type = 11, name = "UnsubAck", message = "UnsubAck")
@Kinds(name = "Mqtt311AckKind", head = "Mqtt311Ack")
internal interface Mqtt311AckWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId
}

@Packet(of = Mqtt311Wire::class, type = 8, name = "Mqtt311Subscribe", message = "Subscribe", flags = 2, head = "Mqtt311SubscribeHead")
internal interface Mqtt311SubscribeWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @RemainingBytes
    @NonZero
    @Field("TopicFilter")
    val subscriptions: List<Mqtt311SubscriptionWire>
}

/** One 3.1.1 SUBSCRIBE entry: a topic filter and its requested QoS. */
@Check(Subscription311Rules::class)
internal interface Mqtt311SubscriptionWire {
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("TopicFilter")
    val filter: LentText

    @WireBytes(1)
    @Field("SubscriptionOptions")
    val qos: RequestedQoS
}

@Packet(of = Mqtt311Wire::class, type = 9, name = "Mqtt311SubAck", message = "SubAck", shape = Shape.Owned)
internal interface Mqtt311SubAckWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @RemainingBytes
    @WireBytes(1)
    @NonZero
    @Field("ReasonCode")
    val returnCodes: List<SubAckReturnCode>
}

@Packet(of = Mqtt311Wire::class, type = 10, name = "Mqtt311Unsubscribe", message = "Unsubscribe", flags = 2, shape = Shape.Owned)
internal interface Mqtt311UnsubscribeWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @RemainingBytes
    @NonZero
    @Field("TopicFilter")
    val filters: List<Mqtt311TopicFilterWire>
}

/** One 3.1.1 UNSUBSCRIBE entry. */
@Check(TopicFilter311Rules::class)
internal interface Mqtt311TopicFilterWire {
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("TopicFilter")
    val filter: LentText
}

@Packet(of = Mqtt311Wire::class, type = 12, name = "PingReq", message = "PingReq")
@Packet(of = Mqtt311Wire::class, type = 13, name = "PingResp", message = "PingResp")
@Packet(of = Mqtt311Wire::class, type = 14, name = "Disconnect", message = "Disconnect")
@Kinds(name = "Mqtt311EmptyKind", head = "Mqtt311Empty")
internal interface Mqtt311EmptyWire
