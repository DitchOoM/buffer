package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.codec.annotations.LengthPrefix
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.annotations.RemainingBytes
import com.ditchoom.buffer.codec.annotations.WireBytes
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.DisconnectReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Interval
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketType
import com.ditchoom.buffer.codec.test.lent.mqtt.PayloadFormat
import com.ditchoom.buffer.codec.test.lent.mqtt.PubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionIdentifiers
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import com.ditchoom.buffer.codec.test.lent.mqtt.UserProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.WireField
import com.ditchoom.buffer.codec.wire.CarriedBy
import com.ditchoom.buffer.codec.wire.Check
import com.ditchoom.buffer.codec.wire.Field
import com.ditchoom.buffer.codec.wire.Find
import com.ditchoom.buffer.codec.wire.FlagBits
import com.ditchoom.buffer.codec.wire.Frame
import com.ditchoom.buffer.codec.wire.Kinds
import com.ditchoom.buffer.codec.wire.Lent
import com.ditchoom.buffer.codec.wire.LentBytes
import com.ditchoom.buffer.codec.wire.LentText
import com.ditchoom.buffer.codec.wire.NonZero
import com.ditchoom.buffer.codec.wire.Packet
import com.ditchoom.buffer.codec.wire.Repeated
import com.ditchoom.buffer.codec.wire.Shape
import com.ditchoom.buffer.codec.wire.Tag
import com.ditchoom.buffer.codec.wire.TagBlock
import com.ditchoom.buffer.codec.wire.TagKind
import com.ditchoom.buffer.codec.wire.TagSpace
import com.ditchoom.buffer.codec.wire.Tail
import com.ditchoom.buffer.codec.wire.Text

/*
 * MQTT 5.0 PUBLISH, PUBACK / PUBREC and DISCONNECT as lent-head schemas. The hand-written codecs
 * in `lent.mqtt` are the oracle these generated codecs must match byte for byte and failure for
 * failure.
 */

@Frame(
    name = "Mqtt5Frames",
    messages = PacketType::class,
    fields = WireField::class,
    failures = MqttFailures::class,
    encodeFailures = MqttEncodeFailures::class,
    lengthField = "RemainingLength",
)
internal interface Mqtt5Wire

@Packet(of = Mqtt5Wire::class, type = 3, name = "Mqtt5Publish", message = "Publish", head = "Mqtt5PublishHead")
@Check(PublishTopicPresent::class)
internal interface Mqtt5PublishWire {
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

    val properties: PublishPropertiesWire

    @RemainingBytes
    @Lent
    val payload: LentBytes
}

@Packet(of = Mqtt5Wire::class, type = 4, name = "PubAck", message = "PubAck")
@Packet(of = Mqtt5Wire::class, type = 5, name = "PubRec", message = "PubRec")
@Kinds(name = "Mqtt5PubAckKind", head = "Mqtt5PublishAck")
internal interface Mqtt5PubAckWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @WireBytes(1)
    @Tail
    @Field("ReasonCode")
    val reason: PubAckReason

    @Tail
    val properties: AckPropertiesWire
}

@Packet(
    of = Mqtt5Wire::class,
    type = 14,
    name = "Mqtt5Disconnect",
    message = "Disconnect",
    shape = Shape.Owned,
    defaultName = "Normal",
)
internal interface Mqtt5DisconnectWire {
    @WireBytes(1)
    @Tail
    @Field("ReasonCode")
    val reason: DisconnectReason

    @Tail
    val properties: DisconnectPropertiesWire
}

@TagBlock(of = Mqtt5Wire::class, name = "PublishProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface PublishPropertiesWire {
    @Tag(0x01, TagKind.U8)
    val payloadFormat: PayloadFormat

    @Tag(0x02, TagKind.U32)
    val messageExpiry: Interval

    @Tag(0x23, TagKind.U16)
    @NonZero
    @Find
    val topicAlias: TopicAlias

    @Tag(0x08, TagKind.Text, field = "ResponseTopic")
    @Text(encodingForbids = "\u0000", forbids = "+#")
    val responseTopic: TextProperty

    @Tag(0x09, TagKind.Binary, field = "CorrelationData")
    val correlationData: BinaryProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties

    @Tag(0x0B, TagKind.Vbi, field = "SubscriptionIdentifier")
    @NonZero
    @Repeated
    val subscriptionIdentifiers: SubscriptionIdentifiers

    @Tag(0x03, TagKind.Text, field = "ContentType")
    @Text(encodingForbids = "\u0000")
    val contentType: TextProperty
}

@TagBlock(of = Mqtt5Wire::class, name = "AckProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface AckPropertiesWire {
    @Tag(0x1F, TagKind.Text, field = "ReasonString")
    @Text(encodingForbids = "\u0000")
    val reasonString: TextProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties
}

@TagBlock(of = Mqtt5Wire::class, name = "DisconnectProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface DisconnectPropertiesWire {
    @Tag(0x11, TagKind.U32)
    val sessionExpiry: Interval

    @Tag(0x1F, TagKind.Text, field = "ReasonString")
    @Text(encodingForbids = "\u0000")
    val reasonString: TextProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties

    @Tag(0x1C, TagKind.Text, field = "ServerReference")
    @Text(encodingForbids = "\u0000")
    val serverReference: TextProperty
}

/** The MQTT 5.0 properties of packets this fixture does not generate, so they decode as not allowed rather than unknown. */
@TagSpace(of = Mqtt5Wire::class)
internal interface Mqtt5OtherProperties {
    @Tag(0x12, TagKind.Text)
    val assignedClientIdentifier: Unit

    @Tag(0x13, TagKind.U16)
    val serverKeepAlive: Unit

    @Tag(0x15, TagKind.Text)
    val authenticationMethod: Unit

    @Tag(0x16, TagKind.Binary)
    val authenticationData: Unit

    @Tag(0x17, TagKind.U8)
    val requestProblemInformation: Unit

    @Tag(0x18, TagKind.U32)
    val willDelayInterval: Unit

    @Tag(0x19, TagKind.U8)
    val requestResponseInformation: Unit

    @Tag(0x1A, TagKind.Text)
    val responseInformation: Unit

    @Tag(0x21, TagKind.U16)
    val receiveMaximum: Unit

    @Tag(0x22, TagKind.U16)
    val topicAliasMaximum: Unit

    @Tag(0x24, TagKind.U8)
    val maximumQoS: Unit

    @Tag(0x25, TagKind.U8)
    val retainAvailable: Unit

    @Tag(0x27, TagKind.U32)
    val maximumPacketSize: Unit

    @Tag(0x28, TagKind.U8)
    val wildcardSubscriptionAvailable: Unit

    @Tag(0x29, TagKind.U8)
    val subscriptionIdentifierAvailable: Unit

    @Tag(0x2A, TagKind.U8)
    val sharedSubscriptionAvailable: Unit
}
