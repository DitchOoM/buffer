@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer

/*
 * One final class per property block. Absent fields take the spec's meaning for absence (named on
 * each field); encoding leaves out a field equal to it, so `21 FF FF` (Receive Maximum 65535)
 * decodes to the default and re-encodes as nothing.
 */

/** CONNECT properties (§3.1.2.11). */
class ConnectProperties private constructor(
    /** Absent means 0: the session ends with the connection. */
    val sessionExpiry: Interval,
    val receiveMaximum: ReceiveMaximum,
    val maximumPacketSize: MaximumPacketSize,
    /** 0 (the default) accepts no topic aliases. */
    val topicAliasMaximum: Int,
    val responseInformation: ResponseInformationRequest,
    val problemInformation: ProblemInformationRequest,
    val userProperties: UserProperties,
    val authentication: Authentication,
) {
    fun withSessionExpiry(v: Interval) = copy(sessionExpiry = v)

    fun withReceiveMaximum(v: ReceiveMaximum) = copy(receiveMaximum = v)

    fun withMaximumPacketSize(v: MaximumPacketSize) = copy(maximumPacketSize = v)

    /** Throws [ValueOutOfRange] unless 0 to 65535. */
    fun withTopicAliasMaximum(v: Int) =
        copy(topicAliasMaximum = checkU16(v, ValueOutOfRange.Field.TopicAliasMaximum))

    fun withResponseInformation(v: ResponseInformationRequest) = copy(responseInformation = v)

    fun withProblemInformation(v: ProblemInformationRequest) = copy(problemInformation = v)

    fun withUserProperties(v: UserProperties) = copy(userProperties = v)

    fun withAuthentication(v: Authentication) = copy(authentication = v)

    private fun copy(
        sessionExpiry: Interval = this.sessionExpiry,
        receiveMaximum: ReceiveMaximum = this.receiveMaximum,
        maximumPacketSize: MaximumPacketSize = this.maximumPacketSize,
        topicAliasMaximum: Int = this.topicAliasMaximum,
        responseInformation: ResponseInformationRequest = this.responseInformation,
        problemInformation: ProblemInformationRequest = this.problemInformation,
        userProperties: UserProperties = this.userProperties,
        authentication: Authentication = this.authentication,
    ) = ConnectProperties(
        sessionExpiry,
        receiveMaximum,
        maximumPacketSize,
        topicAliasMaximum,
        responseInformation,
        problemInformation,
        userProperties,
        authentication,
    )

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.interval(Prop.SESSION_EXPIRY, sessionExpiry)
        if (receiveMaximum.value != 0xFFFF) n += w.two(Prop.RECEIVE_MAXIMUM, receiveMaximum.value)
        n += maximumPacketSize.fold({ 0 }, { w.four(Prop.MAXIMUM_PACKET_SIZE, it) })
        if (topicAliasMaximum != 0) n += w.two(Prop.TOPIC_ALIAS_MAXIMUM, topicAliasMaximum)
        if (responseInformation == ResponseInformationRequest.Requested) n += w.byte(Prop.REQUEST_RESPONSE_INFO, 1)
        if (problemInformation == ProblemInformationRequest.NotRequested) n += w.byte(Prop.REQUEST_PROBLEM_INFO, 0)
        n += w.user(userProperties)
        n += w.authentication(authentication)
        return n
    }

    override fun toString(): String =
        "ConnectProperties($sessionExpiry, $receiveMaximum, $maximumPacketSize, topicAliasMaximum=$topicAliasMaximum, " +
            "$responseInformation, $problemInformation, $userProperties, $authentication)"

    companion object {
        val Default: ConnectProperties =
            ConnectProperties(
                Interval.Absent,
                ReceiveMaximum.Default,
                MaximumPacketSize.Unlimited,
                0,
                ResponseInformationRequest.NotRequested,
                ProblemInformationRequest.Requested,
                UserProperties.Empty,
                Authentication.None,
            )
    }

    internal class Sink : CommonSink() {
        var p = Default

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            p =
                when (id) {
                    Prop.SESSION_EXPIRY -> p.copy(sessionExpiry = Interval.wire(value))
                    Prop.RECEIVE_MAXIMUM -> p.copy(receiveMaximum = ReceiveMaximum.wire(value.toInt()))
                    Prop.MAXIMUM_PACKET_SIZE -> p.copy(maximumPacketSize = MaximumPacketSize.wire(value))
                    Prop.TOPIC_ALIAS_MAXIMUM -> p.copy(topicAliasMaximum = value.toInt())
                    Prop.REQUEST_RESPONSE_INFO -> p.copy(responseInformation = responseRequest(value))
                    Prop.REQUEST_PROBLEM_INFO -> p.copy(problemInformation = problemRequest(value))
                    else -> p
                }
        }

        val auth = AuthCollector()

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) = auth.text(id, input, start, length)

        override fun binary(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) = auth.binary(id, input, start, length)

        fun build(): ConnectProperties = p.copy(userProperties = userProperties(), authentication = auth.build())
    }
}

/** Will properties (§3.1.3.2), carried in the CONNECT payload. */
class WillProperties private constructor(
    /** Absent means 0: publish the will at once. */
    val willDelay: Interval,
    val payloadFormat: PayloadFormat,
    /** Absent means the message never expires. */
    val messageExpiry: Interval,
    val contentType: TextProperty,
    val responseTopic: TextProperty,
    val correlationData: BinaryProperty,
    val userProperties: UserProperties,
) {
    fun withWillDelay(v: Interval) = copy(willDelay = v)

    fun withPayloadFormat(v: PayloadFormat) = copy(payloadFormat = v)

    fun withMessageExpiry(v: Interval) = copy(messageExpiry = v)

    fun withContentType(v: TextProperty) = copy(contentType = v)

    fun withResponseTopic(v: TextProperty) = copy(responseTopic = v)

    fun withCorrelationData(v: BinaryProperty) = copy(correlationData = v)

    fun withUserProperties(v: UserProperties) = copy(userProperties = v)

    private fun copy(
        willDelay: Interval = this.willDelay,
        payloadFormat: PayloadFormat = this.payloadFormat,
        messageExpiry: Interval = this.messageExpiry,
        contentType: TextProperty = this.contentType,
        responseTopic: TextProperty = this.responseTopic,
        correlationData: BinaryProperty = this.correlationData,
        userProperties: UserProperties = this.userProperties,
    ) = WillProperties(willDelay, payloadFormat, messageExpiry, contentType, responseTopic, correlationData, userProperties)

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.interval(Prop.WILL_DELAY, willDelay)
        if (payloadFormat == PayloadFormat.Utf8) n += w.byte(Prop.PAYLOAD_FORMAT, 1)
        n += w.interval(Prop.MESSAGE_EXPIRY, messageExpiry)
        n += w.text(Prop.CONTENT_TYPE, contentType, TextKind.Plain)
        n += w.text(Prop.RESPONSE_TOPIC, responseTopic, TextKind.TopicName)
        n += w.binary(Prop.CORRELATION_DATA, correlationData)
        n += w.user(userProperties)
        return n
    }

    override fun toString(): String =
        "WillProperties($willDelay, $payloadFormat, $messageExpiry, $contentType, $responseTopic, $correlationData, $userProperties)"

    companion object {
        val Default: WillProperties =
            WillProperties(
                Interval.Absent,
                PayloadFormat.Unspecified,
                Interval.Absent,
                TextProperty.Absent,
                TextProperty.Absent,
                BinaryProperty.Absent,
                UserProperties.Empty,
            )
    }

    internal class Sink : CommonSink() {
        var p = Default

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            p =
                when (id) {
                    Prop.WILL_DELAY -> p.copy(willDelay = Interval.wire(value))
                    Prop.PAYLOAD_FORMAT -> p.copy(payloadFormat = if (value == 1L) PayloadFormat.Utf8 else PayloadFormat.Unspecified)
                    Prop.MESSAGE_EXPIRY -> p.copy(messageExpiry = Interval.wire(value))
                    else -> p
                }
        }

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            val t = TextProperty.Present(MqttText.read(input, start, length))
            p = if (id == Prop.CONTENT_TYPE) p.copy(contentType = t) else p.copy(responseTopic = t)
        }

        override fun binary(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            p = p.copy(correlationData = BinaryProperty.Present(MqttText.copy(input, start, length)))
        }

        fun build(): WillProperties = p.copy(userProperties = userProperties())
    }
}

/** PUBLISH properties (§3.3.2.3). [None] is shared: a PUBLISH without properties allocates nothing for them. */
class PublishProperties private constructor(
    val payloadFormat: PayloadFormat,
    /** Absent means the message never expires. */
    val messageExpiry: Interval,
    val topicAlias: TopicAlias,
    val responseTopic: TextProperty,
    val correlationData: BinaryProperty,
    val userProperties: UserProperties,
    val subscriptionIdentifiers: SubscriptionIdentifiers,
    val contentType: TextProperty,
) {
    fun withPayloadFormat(v: PayloadFormat) = copy(payloadFormat = v)

    fun withMessageExpiry(v: Interval) = copy(messageExpiry = v)

    fun withTopicAlias(v: TopicAlias) = copy(topicAlias = v)

    fun withResponseTopic(v: TextProperty) = copy(responseTopic = v)

    fun withCorrelationData(v: BinaryProperty) = copy(correlationData = v)

    fun withUserProperties(v: UserProperties) = copy(userProperties = v)

    fun withSubscriptionIdentifiers(v: SubscriptionIdentifiers) = copy(subscriptionIdentifiers = v)

    fun withContentType(v: TextProperty) = copy(contentType = v)

    private fun copy(
        payloadFormat: PayloadFormat = this.payloadFormat,
        messageExpiry: Interval = this.messageExpiry,
        topicAlias: TopicAlias = this.topicAlias,
        responseTopic: TextProperty = this.responseTopic,
        correlationData: BinaryProperty = this.correlationData,
        userProperties: UserProperties = this.userProperties,
        subscriptionIdentifiers: SubscriptionIdentifiers = this.subscriptionIdentifiers,
        contentType: TextProperty = this.contentType,
    ) = PublishProperties(
        payloadFormat,
        messageExpiry,
        topicAlias,
        responseTopic,
        correlationData,
        userProperties,
        subscriptionIdentifiers,
        contentType,
    )

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        if (payloadFormat == PayloadFormat.Utf8) n += w.byte(Prop.PAYLOAD_FORMAT, 1)
        n += w.interval(Prop.MESSAGE_EXPIRY, messageExpiry)
        n += topicAlias.fold({ 0 }, { w.two(Prop.TOPIC_ALIAS, it) })
        n += w.text(Prop.RESPONSE_TOPIC, responseTopic, TextKind.TopicName)
        n += w.binary(Prop.CORRELATION_DATA, correlationData)
        n += w.user(userProperties)
        for (k in 0 until subscriptionIdentifiers.size) n += w.vbi(Prop.SUBSCRIPTION_ID, subscriptionIdentifiers[k])
        n += w.text(Prop.CONTENT_TYPE, contentType, TextKind.Plain)
        return n
    }

    override fun toString(): String =
        "PublishProperties($payloadFormat, $messageExpiry, $topicAlias, $responseTopic, $correlationData, $userProperties, " +
            "$subscriptionIdentifiers, $contentType)"

    companion object {
        val None: PublishProperties =
            PublishProperties(
                PayloadFormat.Unspecified,
                Interval.Absent,
                TopicAlias.None,
                TextProperty.Absent,
                BinaryProperty.Absent,
                UserProperties.Empty,
                SubscriptionIdentifiers.Empty,
                TextProperty.Absent,
            )
    }

    internal class Sink : CommonSink() {
        var p = None
        private var ids: IntArray = IntArray(0)

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            when (id) {
                Prop.PAYLOAD_FORMAT -> p = p.copy(payloadFormat = if (value == 1L) PayloadFormat.Utf8 else PayloadFormat.Unspecified)
                Prop.MESSAGE_EXPIRY -> p = p.copy(messageExpiry = Interval.wire(value))
                Prop.TOPIC_ALIAS -> p = p.copy(topicAlias = TopicAlias.wire(value.toInt()))
                Prop.SUBSCRIPTION_ID -> ids += value.toInt()
            }
        }

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            val t = TextProperty.Present(MqttText.read(input, start, length))
            p = if (id == Prop.CONTENT_TYPE) p.copy(contentType = t) else p.copy(responseTopic = t)
        }

        override fun binary(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            p = p.copy(correlationData = BinaryProperty.Present(MqttText.copy(input, start, length)))
        }

        fun build(): PublishProperties {
            val subs = if (ids.isEmpty()) SubscriptionIdentifiers.Empty else SubscriptionIdentifiers.of(ids)
            return p.copy(userProperties = userProperties(), subscriptionIdentifiers = subs)
        }
    }
}

/** The properties of PUBACK, PUBREC, PUBREL, PUBCOMP, SUBACK and UNSUBACK: a reason string and user properties. */
class AckProperties private constructor(
    /** For diagnostics only; branch on the reason code. */
    val reasonString: TextProperty,
    val userProperties: UserProperties,
) {
    fun withReasonString(v: TextProperty) = AckProperties(v, userProperties)

    fun withUserProperties(v: UserProperties) = AckProperties(reasonString, v)

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.text(Prop.REASON_STRING, reasonString, TextKind.Plain)
        n += w.user(userProperties)
        return n
    }

    override fun toString(): String = "AckProperties($reasonString, $userProperties)"

    companion object {
        val None: AckProperties = AckProperties(TextProperty.Absent, UserProperties.Empty)

        internal fun of(sink: CommonSink): AckProperties {
            val user = sink.userProperties()
            if (sink.reasonString === TextProperty.Absent && user === UserProperties.Empty) return None
            return AckProperties(sink.reasonString, user)
        }
    }
}

/** SUBSCRIBE properties (§3.8.2.1). */
class SubscribeProperties private constructor(
    val subscriptionIdentifier: SubscriptionIdentifier,
    val userProperties: UserProperties,
) {
    fun withSubscriptionIdentifier(v: SubscriptionIdentifier) = SubscribeProperties(v, userProperties)

    fun withUserProperties(v: UserProperties) = SubscribeProperties(subscriptionIdentifier, v)

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += subscriptionIdentifier.fold({ 0 }, { w.vbi(Prop.SUBSCRIPTION_ID, it) })
        n += w.user(userProperties)
        return n
    }

    override fun toString(): String = "SubscribeProperties($subscriptionIdentifier, $userProperties)"

    companion object {
        val None: SubscribeProperties = SubscribeProperties(SubscriptionIdentifier.None, UserProperties.Empty)
    }

    internal class Sink : CommonSink() {
        var id = SubscriptionIdentifier.None

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            if (id == Prop.SUBSCRIPTION_ID) this.id = SubscriptionIdentifier.wire(value.toInt())
        }

        fun build(): SubscribeProperties {
            val user = userProperties()
            return if (id == SubscriptionIdentifier.None && user === UserProperties.Empty) None else SubscribeProperties(id, user)
        }
    }
}

/** CONNACK properties (§3.2.2.3). */
class ConnAckProperties private constructor(
    /** Absent means the server takes the session expiry the client asked for. */
    val sessionExpiry: Interval,
    val receiveMaximum: ReceiveMaximum,
    /** Absent means the server accepts QoS 2. */
    val maximumQoS: QoS,
    val retainAvailable: Availability,
    val maximumPacketSize: MaximumPacketSize,
    val assignedClientIdentifier: TextProperty,
    /** 0 (the default) accepts no topic aliases. */
    val topicAliasMaximum: Int,
    /** For diagnostics only; branch on the reason code. */
    val reasonString: TextProperty,
    val userProperties: UserProperties,
    val wildcardSubscriptions: Availability,
    val subscriptionIdentifiers: Availability,
    val sharedSubscriptions: Availability,
    /** Absent means the server takes the client's keep alive. */
    val serverKeepAlive: ServerKeepAlive,
    val responseInformation: TextProperty,
    val serverReference: TextProperty,
    val authentication: Authentication,
) {
    fun withSessionExpiry(v: Interval) = copy(sessionExpiry = v)

    fun withReceiveMaximum(v: ReceiveMaximum) = copy(receiveMaximum = v)

    /** The spec lets a server announce only 0 or 1; QoS 2 is the absent default. */
    fun withMaximumQoS(v: QoS) = copy(maximumQoS = v)

    fun withRetainAvailable(v: Availability) = copy(retainAvailable = v)

    fun withMaximumPacketSize(v: MaximumPacketSize) = copy(maximumPacketSize = v)

    fun withAssignedClientIdentifier(v: TextProperty) = copy(assignedClientIdentifier = v)

    /** Throws [ValueOutOfRange] unless 0 to 65535. */
    fun withTopicAliasMaximum(v: Int) =
        copy(topicAliasMaximum = checkU16(v, ValueOutOfRange.Field.TopicAliasMaximum))

    fun withReasonString(v: TextProperty) = copy(reasonString = v)

    fun withUserProperties(v: UserProperties) = copy(userProperties = v)

    fun withWildcardSubscriptions(v: Availability) = copy(wildcardSubscriptions = v)

    fun withSubscriptionIdentifiers(v: Availability) = copy(subscriptionIdentifiers = v)

    fun withSharedSubscriptions(v: Availability) = copy(sharedSubscriptions = v)

    fun withServerKeepAlive(v: ServerKeepAlive) = copy(serverKeepAlive = v)

    fun withResponseInformation(v: TextProperty) = copy(responseInformation = v)

    fun withServerReference(v: TextProperty) = copy(serverReference = v)

    fun withAuthentication(v: Authentication) = copy(authentication = v)

    private fun copy(
        sessionExpiry: Interval = this.sessionExpiry,
        receiveMaximum: ReceiveMaximum = this.receiveMaximum,
        maximumQoS: QoS = this.maximumQoS,
        retainAvailable: Availability = this.retainAvailable,
        maximumPacketSize: MaximumPacketSize = this.maximumPacketSize,
        assignedClientIdentifier: TextProperty = this.assignedClientIdentifier,
        topicAliasMaximum: Int = this.topicAliasMaximum,
        reasonString: TextProperty = this.reasonString,
        userProperties: UserProperties = this.userProperties,
        wildcardSubscriptions: Availability = this.wildcardSubscriptions,
        subscriptionIdentifiers: Availability = this.subscriptionIdentifiers,
        sharedSubscriptions: Availability = this.sharedSubscriptions,
        serverKeepAlive: ServerKeepAlive = this.serverKeepAlive,
        responseInformation: TextProperty = this.responseInformation,
        serverReference: TextProperty = this.serverReference,
        authentication: Authentication = this.authentication,
    ) = ConnAckProperties(
        sessionExpiry,
        receiveMaximum,
        maximumQoS,
        retainAvailable,
        maximumPacketSize,
        assignedClientIdentifier,
        topicAliasMaximum,
        reasonString,
        userProperties,
        wildcardSubscriptions,
        subscriptionIdentifiers,
        sharedSubscriptions,
        serverKeepAlive,
        responseInformation,
        serverReference,
        authentication,
    )

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.interval(Prop.SESSION_EXPIRY, sessionExpiry)
        if (receiveMaximum.value != 0xFFFF) n += w.two(Prop.RECEIVE_MAXIMUM, receiveMaximum.value)
        if (maximumQoS != QoS.ExactlyOnce) n += w.byte(Prop.MAXIMUM_QOS, maximumQoS.level)
        if (retainAvailable == Availability.NotAvailable) n += w.byte(Prop.RETAIN_AVAILABLE, 0)
        n += maximumPacketSize.fold({ 0 }, { w.four(Prop.MAXIMUM_PACKET_SIZE, it) })
        n += w.text(Prop.ASSIGNED_CLIENT_ID, assignedClientIdentifier, TextKind.Plain)
        if (topicAliasMaximum != 0) n += w.two(Prop.TOPIC_ALIAS_MAXIMUM, topicAliasMaximum)
        n += w.text(Prop.REASON_STRING, reasonString, TextKind.Plain)
        n += w.user(userProperties)
        if (wildcardSubscriptions == Availability.NotAvailable) n += w.byte(Prop.WILDCARD_AVAILABLE, 0)
        if (subscriptionIdentifiers == Availability.NotAvailable) n += w.byte(Prop.SUBSCRIPTION_ID_AVAILABLE, 0)
        if (sharedSubscriptions == Availability.NotAvailable) n += w.byte(Prop.SHARED_AVAILABLE, 0)
        n += serverKeepAlive.fold({ 0 }, { w.two(Prop.SERVER_KEEP_ALIVE, it.seconds) })
        n += w.text(Prop.RESPONSE_INFO, responseInformation, TextKind.Plain)
        n += w.text(Prop.SERVER_REFERENCE, serverReference, TextKind.Plain)
        n += w.authentication(authentication)
        return n
    }

    override fun toString(): String =
        "ConnAckProperties($sessionExpiry, $receiveMaximum, maximumQoS=$maximumQoS, retain=$retainAvailable, $maximumPacketSize, " +
            "assigned=$assignedClientIdentifier, topicAliasMaximum=$topicAliasMaximum, reason=$reasonString, $userProperties, " +
            "wildcard=$wildcardSubscriptions, subscriptionIds=$subscriptionIdentifiers, shared=$sharedSubscriptions, " +
            "$serverKeepAlive, responseInformation=$responseInformation, serverReference=$serverReference, $authentication)"

    companion object {
        val Default: ConnAckProperties =
            ConnAckProperties(
                Interval.Absent,
                ReceiveMaximum.Default,
                QoS.ExactlyOnce,
                Availability.Available,
                MaximumPacketSize.Unlimited,
                TextProperty.Absent,
                0,
                TextProperty.Absent,
                UserProperties.Empty,
                Availability.Available,
                Availability.Available,
                Availability.Available,
                ServerKeepAlive.Absent,
                TextProperty.Absent,
                TextProperty.Absent,
                Authentication.None,
            )
    }

    internal class Sink : CommonSink() {
        var p = Default
        val auth = AuthCollector()

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            val available = if (value == 1L) Availability.Available else Availability.NotAvailable
            p =
                when (id) {
                    Prop.SESSION_EXPIRY -> p.copy(sessionExpiry = Interval.wire(value))
                    Prop.RECEIVE_MAXIMUM -> p.copy(receiveMaximum = ReceiveMaximum.wire(value.toInt()))
                    Prop.MAXIMUM_QOS -> p.copy(maximumQoS = QoS.ofLevel(value.toInt()))
                    Prop.RETAIN_AVAILABLE -> p.copy(retainAvailable = available)
                    Prop.MAXIMUM_PACKET_SIZE -> p.copy(maximumPacketSize = MaximumPacketSize.wire(value))
                    Prop.TOPIC_ALIAS_MAXIMUM -> p.copy(topicAliasMaximum = value.toInt())
                    Prop.WILDCARD_AVAILABLE -> p.copy(wildcardSubscriptions = available)
                    Prop.SUBSCRIPTION_ID_AVAILABLE -> p.copy(subscriptionIdentifiers = available)
                    Prop.SHARED_AVAILABLE -> p.copy(sharedSubscriptions = available)
                    Prop.SERVER_KEEP_ALIVE -> p.copy(serverKeepAlive = ServerKeepAlive.of(KeepAlive.unchecked(value.toInt())))
                    else -> p
                }
        }

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            when (id) {
                Prop.AUTH_METHOD -> auth.text(id, input, start, length)
                Prop.REASON_STRING -> super.text(id, input, start, length)
                else -> {
                    val t = TextProperty.Present(MqttText.read(input, start, length))
                    p =
                        when (id) {
                            Prop.ASSIGNED_CLIENT_ID -> p.copy(assignedClientIdentifier = t)
                            Prop.RESPONSE_INFO -> p.copy(responseInformation = t)
                            else -> p.copy(serverReference = t)
                        }
                }
            }
        }

        override fun binary(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) = auth.binary(id, input, start, length)

        fun build(): ConnAckProperties =
            p.copy(reasonString = reasonString, userProperties = userProperties(), authentication = auth.build())
    }
}

/** Server Keep Alive (§3.2.2.3.14): [Absent] keeps the client's value, else the server's. */
@kotlin.jvm.JvmInline
value class ServerKeepAlive private constructor(
    @PublishedApi internal val raw: Int,
) {
    inline fun <R> fold(
        absent: () -> R,
        keepAlive: (KeepAlive) -> R,
    ): R = if (raw < 0) absent() else keepAlive(KeepAlive.unchecked(raw))

    override fun toString(): String = fold({ "ServerKeepAlive.Absent" }, { "ServerKeepAlive($it)" })

    companion object {
        val Absent: ServerKeepAlive = ServerKeepAlive(-1)

        fun of(keepAlive: KeepAlive): ServerKeepAlive = ServerKeepAlive(keepAlive.seconds)
    }
}

/** DISCONNECT properties (§3.14.2.2). */
class DisconnectProperties private constructor(
    /** Absent leaves the session expiry set at CONNECT. */
    val sessionExpiry: Interval,
    /** For diagnostics only; branch on the reason code. */
    val reasonString: TextProperty,
    val userProperties: UserProperties,
    val serverReference: TextProperty,
) {
    fun withSessionExpiry(v: Interval) = DisconnectProperties(v, reasonString, userProperties, serverReference)

    fun withReasonString(v: TextProperty) = DisconnectProperties(sessionExpiry, v, userProperties, serverReference)

    fun withUserProperties(v: UserProperties) = DisconnectProperties(sessionExpiry, reasonString, v, serverReference)

    fun withServerReference(v: TextProperty) = DisconnectProperties(sessionExpiry, reasonString, userProperties, v)

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.interval(Prop.SESSION_EXPIRY, sessionExpiry)
        n += w.text(Prop.REASON_STRING, reasonString, TextKind.Plain)
        n += w.user(userProperties)
        n += w.text(Prop.SERVER_REFERENCE, serverReference, TextKind.Plain)
        return n
    }

    override fun toString(): String = "DisconnectProperties($sessionExpiry, $reasonString, $userProperties, $serverReference)"

    companion object {
        val None: DisconnectProperties =
            DisconnectProperties(Interval.Absent, TextProperty.Absent, UserProperties.Empty, TextProperty.Absent)
    }

    internal class Sink : CommonSink() {
        var sessionExpiry = Interval.Absent
        var serverReference: TextProperty = TextProperty.Absent

        override fun scalar(
            id: Int,
            value: Long,
        ) {
            if (id == Prop.SESSION_EXPIRY) sessionExpiry = Interval.wire(value)
        }

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            if (id == Prop.SERVER_REFERENCE) {
                serverReference = TextProperty.Present(MqttText.read(input, start, length))
            } else {
                super.text(id, input, start, length)
            }
        }

        fun build(): DisconnectProperties = DisconnectProperties(sessionExpiry, reasonString, userProperties(), serverReference)
    }
}

/** AUTH properties (§3.15.2.2). */
class AuthProperties private constructor(
    val authentication: Authentication,
    /** For diagnostics only; branch on the reason code. */
    val reasonString: TextProperty,
    val userProperties: UserProperties,
) {
    fun withAuthentication(v: Authentication) = AuthProperties(v, reasonString, userProperties)

    fun withReasonString(v: TextProperty) = AuthProperties(authentication, v, userProperties)

    fun withUserProperties(v: UserProperties) = AuthProperties(authentication, reasonString, v)

    internal fun write(w: PropertyWriter): Int {
        var n = 0
        n += w.authentication(authentication)
        n += w.text(Prop.REASON_STRING, reasonString, TextKind.Plain)
        n += w.user(userProperties)
        return n
    }

    override fun toString(): String = "AuthProperties($authentication, $reasonString, $userProperties)"

    companion object {
        val None: AuthProperties = AuthProperties(Authentication.None, TextProperty.Absent, UserProperties.Empty)
    }

    internal class Sink : CommonSink() {
        val auth = AuthCollector()

        override fun text(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) {
            if (id == Prop.AUTH_METHOD) auth.text(id, input, start, length) else super.text(id, input, start, length)
        }

        override fun binary(
            id: Int,
            input: ReadBuffer,
            start: Int,
            length: Int,
        ) = auth.binary(id, input, start, length)

        fun build(): AuthProperties = AuthProperties(auth.build(), reasonString, userProperties())
    }
}

/** Gathers the Authentication Method and Data; the reader has already refused data without a method. */
internal class AuthCollector {
    private var method: TextProperty = TextProperty.Absent
    private var data: BinaryProperty = BinaryProperty.Absent

    fun text(
        id: Int,
        input: ReadBuffer,
        start: Int,
        length: Int,
    ) {
        if (id == Prop.AUTH_METHOD) method = TextProperty.Present(MqttText.read(input, start, length))
    }

    fun binary(
        id: Int,
        input: ReadBuffer,
        start: Int,
        length: Int,
    ) {
        if (id == Prop.AUTH_DATA) data = BinaryProperty.Present(MqttText.copy(input, start, length))
    }

    fun build(): Authentication =
        when (val m = method) {
            TextProperty.Absent -> Authentication.None
            is TextProperty.Present -> Authentication.Method(m.text, data)
        }
}

private fun checkU16(
    v: Int,
    field: ValueOutOfRange.Field,
): Int {
    if (v !in 0..0xFFFF) {
        throw ValueOutOfRange(field, v.toLong())
    }
    return v
}

private fun responseRequest(value: Long): ResponseInformationRequest =
    if (value == 1L) ResponseInformationRequest.Requested else ResponseInformationRequest.NotRequested

private fun problemRequest(value: Long): ProblemInformationRequest =
    if (value == 0L) ProblemInformationRequest.NotRequested else ProblemInformationRequest.Requested
