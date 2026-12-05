package com.ditchoom.buffer.codec.test.lent.mqtt

/** A field of a control packet, named so failures say where they happened without text. */
enum class WireField {
    RemainingLength,
    ProtocolName,
    ProtocolLevel,
    ConnectFlags,
    ConnAckFlags,
    KeepAlive,
    PacketIdentifier,
    ClientId,
    WillTopic,
    WillPayload,
    WillQoS,
    Username,
    Password,
    TopicName,
    TopicFilter,
    SubscriptionOptions,
    ReasonCode,
    PropertyLength,
    PropertyIdentifier,
    ContentType,
    ResponseTopic,
    CorrelationData,
    SubscriptionIdentifier,
    AssignedClientIdentifier,
    AuthenticationMethod,
    AuthenticationData,
    ResponseInformation,
    ServerReference,
    ReasonString,
    UserPropertyName,
    UserPropertyValue,
}

/** What is wrong with a UTF-8 string field (§1.5.4) or a topic (§4.7). */
enum class TextProblem {
    /** Not well-formed UTF-8, or it encodes a surrogate. */
    IllFormed,

    /** It encodes U+0000. */
    NullCharacter,

    /** A topic name holds `+` or `#`. */
    WildcardInTopicName,

    /** A topic filter's `+` or `#` is not a whole level, or `#` is not last. */
    MisplacedWildcard,

    /** A topic name or filter of zero bytes where the spec needs at least one. */
    Empty,
}

/**
 * Why received bytes are not an acceptable packet. The three branches are the three MQTT 5.0
 * reactions: [Malformed] (reason 0x81), [ProtocolError] (0x82) and [TooLarge] (0x95). A 3.1.1
 * peer is disconnected for any of them. Every leaf carries numbers and names, never text.
 */
sealed interface DecodeFailure {
    sealed interface Malformed : DecodeFailure

    sealed interface ProtocolError : DecodeFailure

    /** The high nibble is 0, or 15 on 3.1.1. */
    class ReservedPacketType(
        val nibble: Int,
    ) : Malformed {
        override fun toString(): String = "ReservedPacketType($nibble)"
    }

    /** The low nibble of the first byte is not what [type] requires, or a PUBLISH has QoS 3 or DUP on QoS 0. */
    class InvalidFlags(
        val type: PacketType,
        val flags: Int,
    ) : Malformed {
        override fun toString(): String = "InvalidFlags($type, $flags)"
    }

    /** A variable byte integer runs past four bytes or is not in its shortest form (§1.5.5). */
    class InvalidVariableByteInteger(
        val field: WireField,
    ) : Malformed {
        override fun toString(): String = "InvalidVariableByteInteger($field)"
    }

    /** The fields of [type] need [consumed] bytes but the length that bounds them says [declared]. */
    class LengthMismatch(
        val type: PacketType,
        val field: WireField,
        val declared: Int,
        val consumed: Int,
    ) : Malformed {
        override fun toString(): String = "LengthMismatch($type, $field, declared=$declared, consumed=$consumed)"
    }

    class InvalidText(
        val field: WireField,
        val problem: TextProblem,
    ) : Malformed {
        override fun toString(): String = "InvalidText($field, $problem)"
    }

    /** A reserved bit is set in [field]. */
    class ReservedBitSet(
        val field: WireField,
        val value: Int,
    ) : Malformed {
        override fun toString(): String = "ReservedBitSet($field, $value)"
    }

    /** A QoS of 3 in [field]. */
    class InvalidQoS(
        val field: WireField,
    ) : Malformed {
        override fun toString(): String = "InvalidQoS($field)"
    }

    /** A property identifier MQTT 5.0 does not define. */
    class UnknownProperty(
        val identifier: Int,
    ) : Malformed {
        override fun toString(): String = "UnknownProperty($identifier)"
    }

    /** A property [type] may not carry (§2.2.2.2). */
    class PropertyNotAllowed(
        val type: PacketType,
        val identifier: Int,
    ) : ProtocolError {
        override fun toString(): String = "PropertyNotAllowed($type, $identifier)"
    }

    /** A property that may appear once appears again. */
    class DuplicateProperty(
        val identifier: Int,
    ) : ProtocolError {
        override fun toString(): String = "DuplicateProperty($identifier)"
    }

    /** A property value outside what the spec allows (a zero Receive Maximum, a Payload Format of 2, …). */
    class InvalidPropertyValue(
        val identifier: Int,
        val value: Long,
    ) : ProtocolError {
        override fun toString(): String = "InvalidPropertyValue($identifier, $value)"
    }

    /** A packet identifier of zero on [type]. */
    class ZeroPacketId(
        val type: PacketType,
    ) : ProtocolError {
        override fun toString(): String = "ZeroPacketId($type)"
    }

    /** A CONNECT whose protocol name is not `MQTT`. */
    object InvalidProtocolName : ProtocolError {
        override fun toString(): String = "InvalidProtocolName"
    }

    /** A CONNECT for a protocol level this codec does not speak. */
    class UnsupportedProtocolLevel(
        val level: Int,
    ) : ProtocolError {
        override fun toString(): String = "UnsupportedProtocolLevel($level)"
    }

    /** Will QoS or Will Retain set while the Will flag is clear. */
    object WillFlagsWithoutWill : ProtocolError {
        override fun toString(): String = "WillFlagsWithoutWill"
    }

    /** 3.1.1 only: a password flag without a user name flag. */
    object PasswordWithoutUsername : ProtocolError {
        override fun toString(): String = "PasswordWithoutUsername"
    }

    /** A SUBSCRIBE, UNSUBSCRIBE, SUBACK or UNSUBACK with nothing in its list. */
    class EmptyList(
        val type: PacketType,
    ) : ProtocolError {
        override fun toString(): String = "EmptyList($type)"
    }

    /** A subscription's Retain Handling of 3. */
    object InvalidRetainHandling : ProtocolError {
        override fun toString(): String = "InvalidRetainHandling"
    }

    /** No Local on a shared subscription (§3.8.3.1). */
    object NoLocalOnSharedSubscription : ProtocolError {
        override fun toString(): String = "NoLocalOnSharedSubscription"
    }

    /** Authentication Data without an Authentication Method. */
    object AuthenticationDataWithoutMethod : ProtocolError {
        override fun toString(): String = "AuthenticationDataWithoutMethod"
    }

    /** A PUBLISH with an empty topic name and no Topic Alias. */
    object TopicNameMissing : ProtocolError {
        override fun toString(): String = "TopicNameMissing"
    }

    /** A CONNACK that refuses the connection yet says a session is present. */
    object SessionPresentOnRefusal : ProtocolError {
        override fun toString(): String = "SessionPresentOnRefusal"
    }

    /** [type] declares [totalBytes] in all, past the [limit] the receiver set. Refused from the fixed header. */
    class TooLarge(
        val type: PacketType,
        val totalBytes: Long,
        val limit: Int,
    ) : DecodeFailure {
        override fun toString(): String = "TooLarge($type, $totalBytes > $limit)"
    }
}

/** Received bytes are not an acceptable packet; [failure] says why. Thrown only for bad input. */
class MqttDecodeException(
    val failure: DecodeFailure,
) : RuntimeException() {
    override val message: String
        get() = failure.toString()
}

/** Why a value cannot be encoded. */
sealed interface EncodeRefusal {
    class TextTooLong(
        val field: WireField,
        val bytes: Int,
    ) : EncodeRefusal {
        override fun toString(): String = "TextTooLong($field, $bytes)"
    }

    class InvalidText(
        val field: WireField,
        val problem: TextProblem,
    ) : EncodeRefusal {
        override fun toString(): String = "InvalidText($field, $problem)"
    }

    class BinaryTooLong(
        val field: WireField,
        val bytes: Int,
    ) : EncodeRefusal {
        override fun toString(): String = "BinaryTooLong($field, $bytes)"
    }

    /** The remaining length would pass 268,435,455 (§2.2.3). */
    class PacketTooLarge(
        val type: PacketType,
        val remainingLength: Long,
    ) : EncodeRefusal {
        override fun toString(): String = "PacketTooLarge($type, $remainingLength)"
    }

    /** SUBSCRIBE, UNSUBSCRIBE, SUBACK and UNSUBACK carry at least one entry. */
    class EmptyList(
        val type: PacketType,
    ) : EncodeRefusal {
        override fun toString(): String = "EmptyList($type)"
    }

    /** No Local on a shared subscription. */
    object NoLocalOnSharedSubscription : EncodeRefusal {
        override fun toString(): String = "NoLocalOnSharedSubscription"
    }

    /** The buffer has [remaining] bytes of room and the packet needs [needed]. */
    class NoRoom(
        val needed: Int,
        val remaining: Int,
    ) : EncodeRefusal {
        override fun toString(): String = "NoRoom(needed=$needed, remaining=$remaining)"
    }
}

/** A value cannot be encoded; [refusal] says why. Nothing was written. */
class MqttEncodeException(
    val refusal: EncodeRefusal,
) : IllegalArgumentException() {
    override val message: String
        get() = refusal.toString()
}
