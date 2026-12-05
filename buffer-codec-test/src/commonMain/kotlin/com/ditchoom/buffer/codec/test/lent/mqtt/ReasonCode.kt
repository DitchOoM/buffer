package com.ditchoom.buffer.codec.test.lent.mqtt


/**
 * An MQTT 5.0 reason code (§2.4). Frozen: the 5.0 spec fixes the set, so these cases never grow.
 * Each packet type has its own sealed view holding only the codes the spec allows on it
 * ([ConnAckReason], [PubAckReason], …) so a `when` over one is exhaustive without `else`. A byte
 * a packet may not carry decodes as [Unrecognized], one shared instance per byte.
 */
sealed interface ReasonCode {
    val raw: Int

    /** Codes of 0x80 and above report a failure (§2.4). */
    val isFailure: Boolean get() = raw >= 0x80

    object Success : ConnAckReason, PubAckReason, PubRelReason, UnsubAckReason, AuthReason {
        override val raw: Int get() = 0x00

        override fun toString(): String = "Success"
    }

    object NormalDisconnection : DisconnectReason {
        override val raw: Int get() = 0x00

        override fun toString(): String = "NormalDisconnection"
    }

    object GrantedQoS0 : SubAckReason.Granted {
        override val raw: Int get() = 0x00
        override val qos: QoS get() = QoS.AtMostOnce

        override fun toString(): String = "GrantedQoS0"
    }

    object GrantedQoS1 : SubAckReason.Granted {
        override val raw: Int get() = 0x01
        override val qos: QoS get() = QoS.AtLeastOnce

        override fun toString(): String = "GrantedQoS1"
    }

    object GrantedQoS2 : SubAckReason.Granted {
        override val raw: Int get() = 0x02
        override val qos: QoS get() = QoS.ExactlyOnce

        override fun toString(): String = "GrantedQoS2"
    }

    object DisconnectWithWillMessage : DisconnectReason {
        override val raw: Int get() = 0x04

        override fun toString(): String = "DisconnectWithWillMessage"
    }

    object NoMatchingSubscribers : PubAckReason {
        override val raw: Int get() = 0x10

        override fun toString(): String = "NoMatchingSubscribers"
    }

    object NoSubscriptionExisted : UnsubAckReason {
        override val raw: Int get() = 0x11

        override fun toString(): String = "NoSubscriptionExisted"
    }

    object ContinueAuthentication : AuthReason {
        override val raw: Int get() = 0x18

        override fun toString(): String = "ContinueAuthentication"
    }

    object ReAuthenticate : AuthReason {
        override val raw: Int get() = 0x19

        override fun toString(): String = "ReAuthenticate"
    }

    object UnspecifiedError : ConnAckReason.Refusal, PubAckReason, SubAckReason, UnsubAckReason, DisconnectReason {
        override val raw: Int get() = 0x80

        override fun toString(): String = "UnspecifiedError"
    }

    object MalformedPacket : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x81

        override fun toString(): String = "MalformedPacket"
    }

    object ProtocolError : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x82

        override fun toString(): String = "ProtocolError"
    }

    object ImplementationSpecificError : ConnAckReason.Refusal, PubAckReason, SubAckReason, UnsubAckReason, DisconnectReason {
        override val raw: Int get() = 0x83

        override fun toString(): String = "ImplementationSpecificError"
    }

    object UnsupportedProtocolVersion : ConnAckReason.Refusal {
        override val raw: Int get() = 0x84

        override fun toString(): String = "UnsupportedProtocolVersion"
    }

    object ClientIdentifierNotValid : ConnAckReason.Refusal {
        override val raw: Int get() = 0x85

        override fun toString(): String = "ClientIdentifierNotValid"
    }

    object BadUserNameOrPassword : ConnAckReason.Refusal {
        override val raw: Int get() = 0x86

        override fun toString(): String = "BadUserNameOrPassword"
    }

    object NotAuthorized : ConnAckReason.Refusal, PubAckReason, SubAckReason, UnsubAckReason, DisconnectReason {
        override val raw: Int get() = 0x87

        override fun toString(): String = "NotAuthorized"
    }

    object ServerUnavailable : ConnAckReason.Refusal {
        override val raw: Int get() = 0x88

        override fun toString(): String = "ServerUnavailable"
    }

    object ServerBusy : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x89

        override fun toString(): String = "ServerBusy"
    }

    object Banned : ConnAckReason.Refusal {
        override val raw: Int get() = 0x8A

        override fun toString(): String = "Banned"
    }

    object ServerShuttingDown : DisconnectReason {
        override val raw: Int get() = 0x8B

        override fun toString(): String = "ServerShuttingDown"
    }

    object BadAuthenticationMethod : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x8C

        override fun toString(): String = "BadAuthenticationMethod"
    }

    object KeepAliveTimeout : DisconnectReason {
        override val raw: Int get() = 0x8D

        override fun toString(): String = "KeepAliveTimeout"
    }

    object SessionTakenOver : DisconnectReason {
        override val raw: Int get() = 0x8E

        override fun toString(): String = "SessionTakenOver"
    }

    object TopicFilterInvalid : SubAckReason, UnsubAckReason, DisconnectReason {
        override val raw: Int get() = 0x8F

        override fun toString(): String = "TopicFilterInvalid"
    }

    object TopicNameInvalid : ConnAckReason.Refusal, PubAckReason, DisconnectReason {
        override val raw: Int get() = 0x90

        override fun toString(): String = "TopicNameInvalid"
    }

    object PacketIdentifierInUse : PubAckReason, SubAckReason, UnsubAckReason {
        override val raw: Int get() = 0x91

        override fun toString(): String = "PacketIdentifierInUse"
    }

    object PacketIdentifierNotFound : PubRelReason {
        override val raw: Int get() = 0x92

        override fun toString(): String = "PacketIdentifierNotFound"
    }

    object ReceiveMaximumExceeded : DisconnectReason {
        override val raw: Int get() = 0x93

        override fun toString(): String = "ReceiveMaximumExceeded"
    }

    object TopicAliasInvalid : DisconnectReason {
        override val raw: Int get() = 0x94

        override fun toString(): String = "TopicAliasInvalid"
    }

    object PacketTooLarge : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x95

        override fun toString(): String = "PacketTooLarge"
    }

    object MessageRateTooHigh : DisconnectReason {
        override val raw: Int get() = 0x96

        override fun toString(): String = "MessageRateTooHigh"
    }

    object QuotaExceeded : ConnAckReason.Refusal, PubAckReason, SubAckReason, DisconnectReason {
        override val raw: Int get() = 0x97

        override fun toString(): String = "QuotaExceeded"
    }

    object AdministrativeAction : DisconnectReason {
        override val raw: Int get() = 0x98

        override fun toString(): String = "AdministrativeAction"
    }

    object PayloadFormatInvalid : ConnAckReason.Refusal, PubAckReason, DisconnectReason {
        override val raw: Int get() = 0x99

        override fun toString(): String = "PayloadFormatInvalid"
    }

    object RetainNotSupported : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x9A

        override fun toString(): String = "RetainNotSupported"
    }

    object QoSNotSupported : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x9B

        override fun toString(): String = "QoSNotSupported"
    }

    object UseAnotherServer : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x9C

        override fun toString(): String = "UseAnotherServer"
    }

    object ServerMoved : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x9D

        override fun toString(): String = "ServerMoved"
    }

    object SharedSubscriptionsNotSupported : SubAckReason, DisconnectReason {
        override val raw: Int get() = 0x9E

        override fun toString(): String = "SharedSubscriptionsNotSupported"
    }

    object ConnectionRateExceeded : ConnAckReason.Refusal, DisconnectReason {
        override val raw: Int get() = 0x9F

        override fun toString(): String = "ConnectionRateExceeded"
    }

    object MaximumConnectTime : DisconnectReason {
        override val raw: Int get() = 0xA0

        override fun toString(): String = "MaximumConnectTime"
    }

    object SubscriptionIdentifiersNotSupported : SubAckReason, DisconnectReason {
        override val raw: Int get() = 0xA1

        override fun toString(): String = "SubscriptionIdentifiersNotSupported"
    }

    object WildcardSubscriptionsNotSupported : SubAckReason, DisconnectReason {
        override val raw: Int get() = 0xA2

        override fun toString(): String = "WildcardSubscriptionsNotSupported"
    }

    /** A byte the receiving packet type may not carry. One shared instance per byte. */
    class Unrecognized private constructor(
        override val raw: Int,
    ) : ConnAckReason.Refusal,
        PubAckReason,
        PubRelReason,
        SubAckReason,
        UnsubAckReason,
        DisconnectReason,
        AuthReason {
        override fun toString(): String = "Unrecognized($raw)"

        internal companion object {
            val table: Array<Unrecognized> = Array(256) { Unrecognized(it) }
        }
    }
}

/** The reason codes a CONNACK may carry (§3.2.2.2). */
sealed interface ConnAckReason : ReasonCode {
    /** Every code but [ReasonCode.Success]: the server refused the connection. */
    sealed interface Refusal : ConnAckReason

    companion object {
        private val table = ReasonTables.build { it is ConnAckReason }

        fun of(raw: Int): ConnAckReason = table[raw and 0xFF] as ConnAckReason
    }
}

/** The reason codes a PUBACK or PUBREC may carry (§3.4.2.1, §3.5.2.1). */
sealed interface PubAckReason : ReasonCode {
    companion object {
        private val table = ReasonTables.build { it is PubAckReason }

        fun of(raw: Int): PubAckReason = table[raw and 0xFF] as PubAckReason

        // generator contract (@Scalar @Tail)
        val Default: PubAckReason get() = ReasonCode.Success

        fun fromWire(raw: Int): PubAckReason = of(raw)

        fun toWire(value: PubAckReason): Int = value.raw
    }
}

/** The reason codes a PUBREL or PUBCOMP may carry (§3.6.2.1, §3.7.2.1). */
sealed interface PubRelReason : ReasonCode {
    companion object {
        private val table = ReasonTables.build { it is PubRelReason }

        fun of(raw: Int): PubRelReason = table[raw and 0xFF] as PubRelReason
    }
}

/** The reason codes a SUBACK may carry (§3.9.3). */
sealed interface SubAckReason : ReasonCode {
    /** The subscription is in place at this maximum QoS. */
    sealed interface Granted : SubAckReason {
        val qos: QoS
    }

    companion object {
        private val table = ReasonTables.build { it is SubAckReason }

        fun of(raw: Int): SubAckReason = table[raw and 0xFF] as SubAckReason

        fun granted(qos: QoS): Granted =
            when (qos) {
                QoS.AtMostOnce -> ReasonCode.GrantedQoS0
                QoS.AtLeastOnce -> ReasonCode.GrantedQoS1
                QoS.ExactlyOnce -> ReasonCode.GrantedQoS2
            }
    }
}

/** The reason codes an UNSUBACK may carry (§3.11.3). */
sealed interface UnsubAckReason : ReasonCode {
    companion object {
        private val table = ReasonTables.build { it is UnsubAckReason }

        fun of(raw: Int): UnsubAckReason = table[raw and 0xFF] as UnsubAckReason
    }
}

/** The reason codes a DISCONNECT may carry (§3.14.2.1). */
sealed interface DisconnectReason : ReasonCode {
    companion object {
        private val table = ReasonTables.build { it is DisconnectReason }

        fun of(raw: Int): DisconnectReason = table[raw and 0xFF] as DisconnectReason

        // generator contract (@Scalar @Tail)
        val Default: DisconnectReason get() = ReasonCode.NormalDisconnection

        fun fromWire(raw: Int): DisconnectReason = of(raw)

        fun toWire(value: DisconnectReason): Int = value.raw
    }
}

/** The reason codes an AUTH may carry (§3.15.2.1). */
sealed interface AuthReason : ReasonCode {
    companion object {
        private val table = ReasonTables.build { it is AuthReason }

        fun of(raw: Int): AuthReason = table[raw and 0xFF] as AuthReason
    }
}

private object ReasonTables {
    private val all: List<ReasonCode> =
        listOf(
            ReasonCode.Success,
            ReasonCode.NormalDisconnection,
            ReasonCode.GrantedQoS0,
            ReasonCode.GrantedQoS1,
            ReasonCode.GrantedQoS2,
            ReasonCode.DisconnectWithWillMessage,
            ReasonCode.NoMatchingSubscribers,
            ReasonCode.NoSubscriptionExisted,
            ReasonCode.ContinueAuthentication,
            ReasonCode.ReAuthenticate,
            ReasonCode.UnspecifiedError,
            ReasonCode.MalformedPacket,
            ReasonCode.ProtocolError,
            ReasonCode.ImplementationSpecificError,
            ReasonCode.UnsupportedProtocolVersion,
            ReasonCode.ClientIdentifierNotValid,
            ReasonCode.BadUserNameOrPassword,
            ReasonCode.NotAuthorized,
            ReasonCode.ServerUnavailable,
            ReasonCode.ServerBusy,
            ReasonCode.Banned,
            ReasonCode.ServerShuttingDown,
            ReasonCode.BadAuthenticationMethod,
            ReasonCode.KeepAliveTimeout,
            ReasonCode.SessionTakenOver,
            ReasonCode.TopicFilterInvalid,
            ReasonCode.TopicNameInvalid,
            ReasonCode.PacketIdentifierInUse,
            ReasonCode.PacketIdentifierNotFound,
            ReasonCode.ReceiveMaximumExceeded,
            ReasonCode.TopicAliasInvalid,
            ReasonCode.PacketTooLarge,
            ReasonCode.MessageRateTooHigh,
            ReasonCode.QuotaExceeded,
            ReasonCode.AdministrativeAction,
            ReasonCode.PayloadFormatInvalid,
            ReasonCode.RetainNotSupported,
            ReasonCode.QoSNotSupported,
            ReasonCode.UseAnotherServer,
            ReasonCode.ServerMoved,
            ReasonCode.SharedSubscriptionsNotSupported,
            ReasonCode.ConnectionRateExceeded,
            ReasonCode.MaximumConnectTime,
            ReasonCode.SubscriptionIdentifiersNotSupported,
            ReasonCode.WildcardSubscriptionsNotSupported,
        )

    fun build(belongs: (ReasonCode) -> Boolean): Array<ReasonCode> {
        val table = Array<ReasonCode>(256) { ReasonCode.Unrecognized.table[it] }
        for (code in all) if (belongs(code)) table[code.raw] = code
        return table
    }
}
