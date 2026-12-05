package com.ditchoom.buffer.codec.test.lent.mqtt


/** One encoded example of every 5.0 packet shape, with and without properties. */
object Mqtt5Samples {
    private val id = PacketId.of(10)

    val fullConnectProperties: ConnectProperties =
        ConnectProperties.Default
            .withSessionExpiry(Interval.seconds(3600))
            .withReceiveMaximum(ReceiveMaximum.of(20))
            .withMaximumPacketSize(MaximumPacketSize.bytes(1L shl 20))
            .withTopicAliasMaximum(10)
            .withResponseInformation(ResponseInformationRequest.Requested)
            .withProblemInformation(ProblemInformationRequest.NotRequested)
            .withUserProperties(UserProperties.of("a", "1").plus("a", "2"))
            .withAuthentication(Authentication.Method("SCRAM-SHA-1", BinaryProperty.Present(bytesOf("client-first"))))

    val fullWillProperties: WillProperties =
        WillProperties.Default
            .withWillDelay(Interval.seconds(5))
            .withPayloadFormat(PayloadFormat.Utf8)
            .withMessageExpiry(Interval.seconds(60))
            .withContentType(TextProperty.Present("text/plain"))
            .withResponseTopic(TextProperty.Present("reply/here"))
            .withCorrelationData(BinaryProperty.Present(bytesOf("corr")))
            .withUserProperties(UserProperties.of("k", "v"))

    val fullConnAckProperties: ConnAckProperties =
        ConnAckProperties.Default
            .withSessionExpiry(Interval.seconds(0))
            .withReceiveMaximum(ReceiveMaximum.of(100))
            .withMaximumQoS(QoS.AtLeastOnce)
            .withRetainAvailable(Availability.NotAvailable)
            .withMaximumPacketSize(MaximumPacketSize.bytes(65536))
            .withAssignedClientIdentifier(TextProperty.Present("auto-1"))
            .withTopicAliasMaximum(5)
            .withReasonString(TextProperty.Present("ok"))
            .withUserProperties(UserProperties.of("x", "y"))
            .withWildcardSubscriptions(Availability.NotAvailable)
            .withSubscriptionIdentifiers(Availability.NotAvailable)
            .withSharedSubscriptions(Availability.NotAvailable)
            .withServerKeepAlive(ServerKeepAlive.of(KeepAlive.seconds(30)))
            .withResponseInformation(TextProperty.Present("resp/"))
            .withServerReference(TextProperty.Present("other:1883"))
            .withAuthentication(Authentication.Method("SCRAM-SHA-1", BinaryProperty.Present(bytesOf("server-final"))))

    val fullPublishProperties: PublishProperties =
        PublishProperties.None
            .withPayloadFormat(PayloadFormat.Utf8)
            .withMessageExpiry(Interval.seconds(120))
            .withTopicAlias(TopicAlias.of(3))
            .withResponseTopic(TextProperty.Present("resp/topic"))
            .withCorrelationData(BinaryProperty.Present(bytesOf("cid")))
            .withUserProperties(UserProperties.of("u", "1").plus("u", "2"))
            .withSubscriptionIdentifiers(
                SubscriptionIdentifiers.Empty
                    .plus(SubscriptionIdentifier.of(1))
                    .plus(SubscriptionIdentifier.of(200_000)),
            ).withContentType(TextProperty.Present("application/json"))

    val ackProperties: AckProperties =
        AckProperties.None.withReasonString(TextProperty.Present("why")).withUserProperties(UserProperties.of("n", "v"))

    fun connects(): List<Mqtt5Connect> {
        val wills =
            listOf<Mqtt5Will>(
                Mqtt5Will.None,
                Mqtt5Will.Message("will/t", bytesOf("bye"), QoS.AtLeastOnce, Retain.Retained, WillProperties.Default),
                Mqtt5Will.Message("will/t", bytesOf(""), QoS.ExactlyOnce, Retain.NotRetained, fullWillProperties),
            )
        val credentials =
            listOf(
                Mqtt5Credentials.None,
                Mqtt5Credentials.Username("user"),
                Mqtt5Credentials.Password(bytesOf("pw")),
                Mqtt5Credentials.UsernameAndPassword("user", bytesOf("secret")),
            )
        val out = ArrayList<Mqtt5Connect>()
        for (w in wills) {
            for (c in credentials) {
                out.add(Mqtt5Connect("client-1").withWill(w).withCredentials(c))
            }
        }
        out.add(
            Mqtt5Connect("")
                .withKeepAlive(KeepAlive.Off)
                .withSessionStart(SessionStart.Resume)
                .withProperties(fullConnectProperties),
        )
        out.add(
            Mqtt5Connect("c").withProperties(
                ConnectProperties.Default.withAuthentication(Authentication.Method("PLAIN", BinaryProperty.Absent)),
            ),
        )
        return out
    }

    fun all(): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        for (c in connects()) out += encodeAny(c)
        out += encodeAny(Mqtt5ConnAck.accepted(SessionPresent.Absent, ConnAckProperties.Default))
        out += encodeAny(Mqtt5ConnAck.accepted(SessionPresent.Present, fullConnAckProperties))
        out += encodeAny(Mqtt5ConnAck.refused(ReasonCode.NotAuthorized, ConnAckProperties.Default))
        out +=
            encodeAny(
                Mqtt5ConnAck.refused(
                    ReasonCode.UseAnotherServer,
                    ConnAckProperties.Default.withServerReference(TextProperty.Present("b:1")),
                ),
            )
        for (d in listOf(Delivery.AtMostOnce, Delivery.atLeastOnce(id), Delivery.exactlyOnce(id), Delivery.atLeastOnce(id).redelivered())) {
            for (r in Retain.entries) {
                out += publishBytes(d, r, "a/b", PublishProperties.None, "hello".encodeToByteArray())
            }
        }
        out += publishBytes(Delivery.atLeastOnce(id), Retain.NotRetained, "s/t", fullPublishProperties, ByteArray(300) { it.toByte() })
        out +=
            publishBytes(
                Delivery.AtMostOnce,
                Retain.NotRetained,
                "",
                PublishProperties.None.withTopicAlias(TopicAlias.of(7)),
                "x".encodeToByteArray(),
            )
        out += publishBytes(Delivery.AtMostOnce, Retain.NotRetained, "big", PublishProperties.None, ByteArray(20_000) { (it * 7).toByte() })
        out += publishBytes(Delivery.AtMostOnce, Retain.NotRetained, "empty", PublishProperties.None, ByteArray(0))
        for (kind in Mqtt5PubAckKind.entries) {
            out += encodeAny(AckView(kind, ack(kind, ReasonCode.Success), AckProperties.None))
            out += encodeAny(AckView(kind, ack(kind, ReasonCode.NoMatchingSubscribers), AckProperties.None))
            out += encodeAny(AckView(kind, ack(kind, ReasonCode.QuotaExceeded), ackProperties))
        }
        for (kind in Mqtt5PubRelKind.entries) {
            out += encodeAny(RelView(kind, rel(kind, ReasonCode.Success), AckProperties.None))
            out += encodeAny(RelView(kind, rel(kind, ReasonCode.PacketIdentifierNotFound), AckProperties.None))
            out += encodeAny(RelView(kind, rel(kind, ReasonCode.Success), ackProperties))
        }
        out += encodeAny(Mqtt5Subscribe(id, subscriptions()))
        out +=
            encodeAny(
                Mqtt5Subscribe(id, listOf(Mqtt5Subscription("a/#", SubscriptionOptions.of(QoS.AtLeastOnce)))).withProperties(
                    SubscribeProperties.None
                        .withSubscriptionIdentifier(
                            SubscriptionIdentifier.of(268_435_455),
                        ).withUserProperties(UserProperties.of("p", "q")),
                ),
            )
        out += encodeAny(Mqtt5SubAck(id, listOf(ReasonCode.GrantedQoS0, ReasonCode.GrantedQoS2, ReasonCode.NotAuthorized)))
        out += encodeAny(Mqtt5SubAck(id, listOf(ReasonCode.GrantedQoS1)).withProperties(ackProperties))
        out += encodeAny(Mqtt5Unsubscribe(id, listOf("a/b", "c/+")))
        out += encodeAny(Mqtt5Unsubscribe(id, listOf("a/b")).withUserProperties(UserProperties.of("z", "")))
        out += encodeAny(Mqtt5UnsubAck(id, listOf(ReasonCode.Success, ReasonCode.NoSubscriptionExisted)))
        out += encodeAny(Mqtt5UnsubAck(id, listOf(ReasonCode.TopicFilterInvalid)).withProperties(ackProperties))
        out += encodeAny(Mqtt5Empty.PingReq)
        out += encodeAny(Mqtt5Empty.PingResp)
        out += encodeAny(Mqtt5Disconnect.Normal)
        out += encodeAny(Mqtt5Disconnect(ReasonCode.DisconnectWithWillMessage))
        out +=
            encodeAny(
                Mqtt5Disconnect(
                    ReasonCode.ServerMoved,
                    DisconnectProperties.None
                        .withSessionExpiry(Interval.seconds(9))
                        .withReasonString(TextProperty.Present("moving"))
                        .withUserProperties(UserProperties.of("a", "b"))
                        .withServerReference(TextProperty.Present("new:1883")),
                ),
            )
        out += encodeAny(Mqtt5Auth(ReasonCode.Success, AuthProperties.None))
        out +=
            encodeAny(
                Mqtt5Auth(
                    ReasonCode.ContinueAuthentication,
                    AuthProperties.None
                        .withAuthentication(Authentication.Method("SCRAM-SHA-1", BinaryProperty.Present(bytesOf("data"))))
                        .withReasonString(TextProperty.Present("go"))
                        .withUserProperties(UserProperties.of("k", "v")),
                ),
            )
        out += encodeAny(Mqtt5Auth(ReasonCode.ReAuthenticate, AuthProperties.None))
        return out
    }

    fun subscriptions(): List<Mqtt5Subscription> {
        val out = ArrayList<Mqtt5Subscription>()
        var n = 0
        for (q in QoS.entries) {
            for (l in LocalDelivery.entries) {
                for (r in RetainAsPublished.entries) {
                    for (h in RetainHandling.entries) {
                        val options =
                            SubscriptionOptions
                                .of(q)
                                .withLocalDelivery(l)
                                .withRetainAsPublished(r)
                                .withRetainHandling(h)
                        out.add(Mqtt5Subscription("t/${n++}/+", options))
                    }
                }
            }
        }
        out.add(Mqtt5Subscription("\$share/g/t/#", SubscriptionOptions.of(QoS.AtMostOnce)))
        return out
    }

    fun ack(
        kind: Mqtt5PubAckKind,
        reason: PubAckReason,
    ): Mqtt5PublishAck = decodeAck(kind, reason)

    fun rel(
        kind: Mqtt5PubRelKind,
        reason: PubRelReason,
    ): Mqtt5PublishRelease {
        val b = encoded(kind.wireSize(reason, AckProperties.None)) { kind.encodeInto(it, id, reason, AckProperties.None) }
        return (decodeAny(b) as RelView).ack
    }

    private fun decodeAck(
        kind: Mqtt5PubAckKind,
        reason: PubAckReason,
    ): Mqtt5PublishAck {
        val b = encoded(kind.wireSize(reason, AckProperties.None)) { kind.encodeInto(it, id, reason, AckProperties.None) }
        return (decodeAny(b) as AckView).ack
    }
}
