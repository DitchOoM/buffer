package com.ditchoom.buffer.codec.test.lent.gen

import com.ditchoom.buffer.codec.annotations.LengthPrefix
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.annotations.RemainingBytes
import com.ditchoom.buffer.codec.annotations.When
import com.ditchoom.buffer.codec.annotations.WireBytes
import com.ditchoom.buffer.codec.test.lent.mqtt.AuthReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Availability
import com.ditchoom.buffer.codec.test.lent.mqtt.BinaryProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.ConnAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.Interval
import com.ditchoom.buffer.codec.test.lent.mqtt.KeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.MaximumPacketSize
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.PayloadFormat
import com.ditchoom.buffer.codec.test.lent.mqtt.ProblemInformationRequest
import com.ditchoom.buffer.codec.test.lent.mqtt.PubRelReason
import com.ditchoom.buffer.codec.test.lent.mqtt.QoS
import com.ditchoom.buffer.codec.test.lent.mqtt.ReceiveMaximum
import com.ditchoom.buffer.codec.test.lent.mqtt.ResponseInformationRequest
import com.ditchoom.buffer.codec.test.lent.mqtt.ServerKeepAlive
import com.ditchoom.buffer.codec.test.lent.mqtt.SessionPresent
import com.ditchoom.buffer.codec.test.lent.mqtt.SubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionIdentifier
import com.ditchoom.buffer.codec.test.lent.mqtt.SubscriptionOptions
import com.ditchoom.buffer.codec.test.lent.mqtt.TextProperty
import com.ditchoom.buffer.codec.test.lent.mqtt.UnsubAckReason
import com.ditchoom.buffer.codec.test.lent.mqtt.UserProperties
import com.ditchoom.buffer.codec.wire.Check
import com.ditchoom.buffer.codec.wire.Field
import com.ditchoom.buffer.codec.wire.Kinds
import com.ditchoom.buffer.codec.wire.Lent
import com.ditchoom.buffer.codec.wire.LentText
import com.ditchoom.buffer.codec.wire.NonZero
import com.ditchoom.buffer.codec.wire.Packet
import com.ditchoom.buffer.codec.wire.Repeated
import com.ditchoom.buffer.codec.wire.Shape
import com.ditchoom.buffer.codec.wire.Tag
import com.ditchoom.buffer.codec.wire.TagBlock
import com.ditchoom.buffer.codec.wire.TagKind
import com.ditchoom.buffer.codec.wire.Tail
import com.ditchoom.buffer.codec.wire.Text

/*
 * The rest of MQTT 5.0: CONNECT, CONNACK, PUBREL / PUBCOMP, SUBSCRIBE, SUBACK, UNSUBSCRIBE, UNSUBACK,
 * PINGREQ / PINGRESP and AUTH, on the same root as PUBLISH. Property blocks list their tags in the
 * order the hand-written codecs write them, so equal values give equal bytes.
 */

@Packet(of = Mqtt5Wire::class, type = 1, name = "Mqtt5Connect", message = "Connect", head = "Mqtt5ConnectHead")
@Check(ConnectWillTopic::class)
internal interface Mqtt5ConnectWire {
    @WireBytes(2)
    @Field("ProtocolName")
    val protocolNameLength: ProtocolNameLength

    @WireBytes(4)
    @Field("ProtocolName")
    val protocolName: ProtocolName

    @WireBytes(1)
    @Field("ProtocolLevel")
    val level: ProtocolLevel

    @WireBytes(1)
    @Field("ConnectFlags")
    val flags: ConnectFlags

    @WireBytes(2)
    @Field("KeepAlive")
    val keepAlive: KeepAlive

    val properties: ConnectPropertiesWire

    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("ClientId")
    val clientId: LentText

    @When("flags.hasWill")
    val willProperties: WillPropertiesWire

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

@Packet(of = Mqtt5Wire::class, type = 2, name = "Mqtt5ConnAck", message = "ConnAck", shape = Shape.Owned)
@Check(ConnAckSessionPresent::class)
internal interface Mqtt5ConnAckWire {
    @WireBytes(1)
    @Field("ConnAckFlags")
    val sessionPresent: SessionPresent

    @WireBytes(1)
    @Field("ReasonCode")
    val reason: ConnAckReason

    val properties: ConnAckPropertiesWire
}

@Packet(of = Mqtt5Wire::class, type = 6, name = "PubRel", message = "PubRel", flags = 2)
@Packet(of = Mqtt5Wire::class, type = 7, name = "PubComp", message = "PubComp")
@Kinds(name = "Mqtt5PubRelKind", head = "Mqtt5PublishRelease")
internal interface Mqtt5PubRelWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    @WireBytes(1)
    @Tail
    @Field("ReasonCode")
    val reason: PubRelReason

    @Tail
    val properties: AckPropertiesWire
}

@Packet(of = Mqtt5Wire::class, type = 8, name = "Mqtt5Subscribe", message = "Subscribe", flags = 2, head = "Mqtt5SubscribeHead")
internal interface Mqtt5SubscribeWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    val properties: SubscribePropertiesWire

    @RemainingBytes
    @NonZero
    @Field("TopicFilter")
    val subscriptions: List<Mqtt5SubscriptionWire>
}

/** One SUBSCRIBE entry: a topic filter and its options. */
@Check(SubscriptionRules::class)
internal interface Mqtt5SubscriptionWire {
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("TopicFilter")
    val filter: LentText

    @WireBytes(1)
    @Field("SubscriptionOptions")
    val options: SubscriptionOptions
}

@Packet(of = Mqtt5Wire::class, type = 9, name = "Mqtt5SubAck", message = "SubAck", shape = Shape.Owned)
internal interface Mqtt5SubAckWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    val properties: AckPropertiesWire

    @RemainingBytes
    @WireBytes(1)
    @NonZero
    @Field("ReasonCode")
    val reasons: List<SubAckReason>
}

@Packet(of = Mqtt5Wire::class, type = 10, name = "Mqtt5Unsubscribe", message = "Unsubscribe", flags = 2, shape = Shape.Owned)
internal interface Mqtt5UnsubscribeWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    val properties: UnsubscribePropertiesWire

    @RemainingBytes
    @NonZero
    @Field("TopicFilter")
    val filters: List<Mqtt5TopicFilterWire>
}

/** One UNSUBSCRIBE entry: a topic filter. */
@Check(TopicFilterRules::class)
internal interface Mqtt5TopicFilterWire {
    @LengthPrefixed(LengthPrefix.Short)
    @Lent
    @Text(encodingForbids = "\u0000")
    @Field("TopicFilter")
    val filter: LentText
}

@Packet(of = Mqtt5Wire::class, type = 11, name = "Mqtt5UnsubAck", message = "UnsubAck", shape = Shape.Owned)
internal interface Mqtt5UnsubAckWire {
    @WireBytes(2)
    @NonZero
    @Field("PacketIdentifier")
    val packetId: PacketId

    val properties: AckPropertiesWire

    @RemainingBytes
    @WireBytes(1)
    @NonZero
    @Field("ReasonCode")
    val reasons: List<UnsubAckReason>
}

@Packet(of = Mqtt5Wire::class, type = 12, name = "PingReq", message = "PingReq")
@Packet(of = Mqtt5Wire::class, type = 13, name = "PingResp", message = "PingResp")
@Kinds(name = "Mqtt5PingKind", head = "Mqtt5Ping")
internal interface Mqtt5PingWire

@Packet(of = Mqtt5Wire::class, type = 15, name = "Mqtt5Auth", message = "Auth", shape = Shape.Owned, defaultName = "Success")
internal interface Mqtt5AuthWire {
    @WireBytes(1)
    @Tail(group = 1)
    @Field("ReasonCode")
    val reason: AuthReason

    @Tail(group = 1)
    val properties: AuthPropertiesWire
}

@TagBlock(of = Mqtt5Wire::class, name = "ConnectProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
@Check(AuthenticationDataNeedsMethod::class)
internal interface ConnectPropertiesWire {
    @Tag(0x11, TagKind.U32)
    val sessionExpiry: Interval

    @Tag(0x21, TagKind.U16)
    @NonZero
    val receiveMaximum: ReceiveMaximum

    @Tag(0x27, TagKind.U32)
    @NonZero
    val maximumPacketSize: MaximumPacketSize

    @Tag(0x22, TagKind.U16)
    val topicAliasMaximum: TopicAliasMaximum

    @Tag(0x19, TagKind.U8)
    val responseInformation: ResponseInformationRequest

    @Tag(0x17, TagKind.U8)
    val problemInformation: ProblemInformationRequest

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties

    @Tag(0x15, TagKind.Text, field = "AuthenticationMethod")
    @Text(encodingForbids = "\u0000")
    val authenticationMethod: TextProperty

    @Tag(0x16, TagKind.Binary, field = "AuthenticationData")
    val authenticationData: BinaryProperty
}

@TagBlock(of = Mqtt5Wire::class, name = "WillProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface WillPropertiesWire {
    @Tag(0x18, TagKind.U32)
    val willDelay: Interval

    @Tag(0x01, TagKind.U8)
    val payloadFormat: PayloadFormat

    @Tag(0x02, TagKind.U32)
    val messageExpiry: Interval

    @Tag(0x03, TagKind.Text, field = "ContentType")
    @Text(encodingForbids = "\u0000")
    val contentType: TextProperty

    @Tag(0x08, TagKind.Text, field = "ResponseTopic")
    @Text(encodingForbids = "\u0000", forbids = "+#")
    val responseTopic: TextProperty

    @Tag(0x09, TagKind.Binary, field = "CorrelationData")
    val correlationData: BinaryProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties
}

@TagBlock(of = Mqtt5Wire::class, name = "ConnAckProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
@Check(AuthenticationDataNeedsMethod::class)
internal interface ConnAckPropertiesWire {
    @Tag(0x11, TagKind.U32)
    val sessionExpiry: Interval

    @Tag(0x21, TagKind.U16)
    @NonZero
    val receiveMaximum: ReceiveMaximum

    @Tag(0x24, TagKind.U8)
    val maximumQoS: QoS

    @Tag(0x25, TagKind.U8)
    val retainAvailable: Availability

    @Tag(0x27, TagKind.U32)
    @NonZero
    val maximumPacketSize: MaximumPacketSize

    @Tag(0x12, TagKind.Text, field = "AssignedClientIdentifier")
    @Text(encodingForbids = "\u0000")
    val assignedClientIdentifier: TextProperty

    @Tag(0x22, TagKind.U16)
    val topicAliasMaximum: TopicAliasMaximum

    @Tag(0x1F, TagKind.Text, field = "ReasonString")
    @Text(encodingForbids = "\u0000")
    val reasonString: TextProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties

    @Tag(0x28, TagKind.U8)
    val wildcardSubscriptions: Availability

    @Tag(0x29, TagKind.U8)
    val subscriptionIdentifiers: Availability

    @Tag(0x2A, TagKind.U8)
    val sharedSubscriptions: Availability

    @Tag(0x13, TagKind.U16)
    val serverKeepAlive: ServerKeepAlive

    @Tag(0x1A, TagKind.Text, field = "ResponseInformation")
    @Text(encodingForbids = "\u0000")
    val responseInformation: TextProperty

    @Tag(0x1C, TagKind.Text, field = "ServerReference")
    @Text(encodingForbids = "\u0000")
    val serverReference: TextProperty

    @Tag(0x15, TagKind.Text, field = "AuthenticationMethod")
    @Text(encodingForbids = "\u0000")
    val authenticationMethod: TextProperty

    @Tag(0x16, TagKind.Binary, field = "AuthenticationData")
    val authenticationData: BinaryProperty
}

@TagBlock(of = Mqtt5Wire::class, name = "SubscribeProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface SubscribePropertiesWire {
    @Tag(0x0B, TagKind.Vbi, field = "SubscriptionIdentifier")
    @NonZero
    val subscriptionIdentifier: SubscriptionIdentifier

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties
}

@TagBlock(of = Mqtt5Wire::class, name = "UnsubscribeProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
internal interface UnsubscribePropertiesWire {
    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties
}

@TagBlock(of = Mqtt5Wire::class, name = "AuthProperties", tagField = "PropertyIdentifier", lengthField = "PropertyLength")
@Check(AuthenticationDataNeedsMethod::class)
internal interface AuthPropertiesWire {
    @Tag(0x15, TagKind.Text, field = "AuthenticationMethod")
    @Text(encodingForbids = "\u0000")
    val authenticationMethod: TextProperty

    @Tag(0x16, TagKind.Binary, field = "AuthenticationData")
    val authenticationData: BinaryProperty

    @Tag(0x1F, TagKind.Text, field = "ReasonString")
    @Text(encodingForbids = "\u0000")
    val reasonString: TextProperty

    @Tag(0x26, TagKind.TextPair, field = "UserPropertyName", pairValueField = "UserPropertyValue")
    @Text(encodingForbids = "\u0000")
    @Repeated
    val userProperties: UserProperties
}
