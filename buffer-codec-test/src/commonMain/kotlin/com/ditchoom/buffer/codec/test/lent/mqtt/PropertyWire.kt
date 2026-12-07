@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.getUnsignedShort
import kotlin.jvm.JvmInline

/** Where a property block sits; decides which identifiers may appear (§2.2.2.2). */
internal enum class Host(
    val type: PacketType,
) {
    Connect(PacketType.Connect),
    Will(PacketType.Connect),
    ConnAck(PacketType.ConnAck),
    Publish(PacketType.Publish),
    PubAck(PacketType.PubAck),
    PubRec(PacketType.PubRec),
    PubRel(PacketType.PubRel),
    PubComp(PacketType.PubComp),
    Subscribe(PacketType.Subscribe),
    SubAck(PacketType.SubAck),
    Unsubscribe(PacketType.Unsubscribe),
    UnsubAck(PacketType.UnsubAck),
    Disconnect(PacketType.Disconnect),
    Auth(PacketType.Auth),
    ;

    val bit: Int get() = 1 shl ordinal
}

internal object Prop {
    const val PAYLOAD_FORMAT = 0x01
    const val MESSAGE_EXPIRY = 0x02
    const val CONTENT_TYPE = 0x03
    const val RESPONSE_TOPIC = 0x08
    const val CORRELATION_DATA = 0x09
    const val SUBSCRIPTION_ID = 0x0B
    const val SESSION_EXPIRY = 0x11
    const val ASSIGNED_CLIENT_ID = 0x12
    const val SERVER_KEEP_ALIVE = 0x13
    const val AUTH_METHOD = 0x15
    const val AUTH_DATA = 0x16
    const val REQUEST_PROBLEM_INFO = 0x17
    const val WILL_DELAY = 0x18
    const val REQUEST_RESPONSE_INFO = 0x19
    const val RESPONSE_INFO = 0x1A
    const val SERVER_REFERENCE = 0x1C
    const val REASON_STRING = 0x1F
    const val RECEIVE_MAXIMUM = 0x21
    const val TOPIC_ALIAS_MAXIMUM = 0x22
    const val TOPIC_ALIAS = 0x23
    const val MAXIMUM_QOS = 0x24
    const val RETAIN_AVAILABLE = 0x25
    const val USER_PROPERTY = 0x26
    const val MAXIMUM_PACKET_SIZE = 0x27
    const val WILDCARD_AVAILABLE = 0x28
    const val SUBSCRIPTION_ID_AVAILABLE = 0x29
    const val SHARED_AVAILABLE = 0x2A

    const val BYTE = 1
    const val TWO = 2
    const val FOUR = 3
    const val VBI = 4
    const val TEXT = 5
    const val BINARY = 6
    const val PAIR = 7

    private val acks = Host.PubAck.bit or Host.PubRec.bit or Host.PubRel.bit or Host.PubComp.bit
    private val all = (1 shl Host.entries.size) - 1

    /** Per identifier: value kind in bits 0-3, allowed hosts from bit 4. 0 = undefined. */
    private val spec = IntArray(0x2B)

    init {
        fun def(
            id: Int,
            kind: Int,
            hosts: Int,
        ) {
            spec[id] = kind or (hosts shl 4)
        }
        val pubWill = Host.Publish.bit or Host.Will.bit
        def(PAYLOAD_FORMAT, BYTE, pubWill)
        def(MESSAGE_EXPIRY, FOUR, pubWill)
        def(CONTENT_TYPE, TEXT, pubWill)
        def(RESPONSE_TOPIC, TEXT, pubWill)
        def(CORRELATION_DATA, BINARY, pubWill)
        def(SUBSCRIPTION_ID, VBI, Host.Publish.bit or Host.Subscribe.bit)
        def(SESSION_EXPIRY, FOUR, Host.Connect.bit or Host.ConnAck.bit or Host.Disconnect.bit)
        def(ASSIGNED_CLIENT_ID, TEXT, Host.ConnAck.bit)
        def(SERVER_KEEP_ALIVE, TWO, Host.ConnAck.bit)
        def(AUTH_METHOD, TEXT, Host.Connect.bit or Host.ConnAck.bit or Host.Auth.bit)
        def(AUTH_DATA, BINARY, Host.Connect.bit or Host.ConnAck.bit or Host.Auth.bit)
        def(REQUEST_PROBLEM_INFO, BYTE, Host.Connect.bit)
        def(WILL_DELAY, FOUR, Host.Will.bit)
        def(REQUEST_RESPONSE_INFO, BYTE, Host.Connect.bit)
        def(RESPONSE_INFO, TEXT, Host.ConnAck.bit)
        def(SERVER_REFERENCE, TEXT, Host.ConnAck.bit or Host.Disconnect.bit)
        def(
            REASON_STRING,
            TEXT,
            Host.ConnAck.bit or acks or Host.SubAck.bit or Host.UnsubAck.bit or Host.Disconnect.bit or Host.Auth.bit,
        )
        def(RECEIVE_MAXIMUM, TWO, Host.Connect.bit or Host.ConnAck.bit)
        def(TOPIC_ALIAS_MAXIMUM, TWO, Host.Connect.bit or Host.ConnAck.bit)
        def(TOPIC_ALIAS, TWO, Host.Publish.bit)
        def(MAXIMUM_QOS, BYTE, Host.ConnAck.bit)
        def(RETAIN_AVAILABLE, BYTE, Host.ConnAck.bit)
        def(USER_PROPERTY, PAIR, all)
        def(MAXIMUM_PACKET_SIZE, FOUR, Host.Connect.bit or Host.ConnAck.bit)
        def(WILDCARD_AVAILABLE, BYTE, Host.ConnAck.bit)
        def(SUBSCRIPTION_ID_AVAILABLE, BYTE, Host.ConnAck.bit)
        def(SHARED_AVAILABLE, BYTE, Host.ConnAck.bit)
    }

    fun kind(id: Int): Int = if (id < spec.size) spec[id] and 0xF else 0

    fun allowed(
        id: Int,
        host: Host,
    ): Boolean = (spec[id] ushr 4) and host.bit != 0

    fun field(id: Int): WireField =
        when (id) {
            CONTENT_TYPE -> WireField.ContentType
            RESPONSE_TOPIC -> WireField.ResponseTopic
            CORRELATION_DATA -> WireField.CorrelationData
            SUBSCRIPTION_ID -> WireField.SubscriptionIdentifier
            ASSIGNED_CLIENT_ID -> WireField.AssignedClientIdentifier
            AUTH_METHOD -> WireField.AuthenticationMethod
            AUTH_DATA -> WireField.AuthenticationData
            RESPONSE_INFO -> WireField.ResponseInformation
            SERVER_REFERENCE -> WireField.ServerReference
            REASON_STRING -> WireField.ReasonString
            else -> WireField.PropertyIdentifier
        }
}

/** Receives each property as the reader validates it. Text and binary values are positions in the lent input. */
internal interface PropertySink {
    fun scalar(
        id: Int,
        value: Long,
    ) = Unit

    fun text(
        id: Int,
        input: ReadBuffer,
        start: Int,
        length: Int,
    ) = Unit

    fun binary(
        id: Int,
        input: ReadBuffer,
        start: Int,
        length: Int,
    ) = Unit

    fun pair(
        input: ReadBuffer,
        nameStart: Int,
        nameLength: Int,
        valueStart: Int,
        valueLength: Int,
    ) = Unit
}

/** Validates and discards: the zero-allocation scan. */
internal object Discard : PropertySink

internal object PropertyReader {
    /**
     * Reads the property block (its length, then the properties) at absolute [lengthAt], ending no
     * later than [end], the body's end. Validates identifiers, hosts, repeats and values; hands each
     * to [sink]. Answers the index just past the block. A block past [end] is a
     * [DecodeFailure.LengthMismatch] counted from [bodyStart], like every other body field.
     */
    fun read(
        input: ReadBuffer,
        bodyStart: Int,
        lengthAt: Int,
        end: Int,
        host: Host,
        sink: PropertySink,
    ): Int {
        val type = host.type
        val lengthRead = VariableByteInteger.read(input, lengthAt, end, WireField.PropertyLength)
        if (lengthRead < 0) mismatch(type, WireField.PropertyLength, end - bodyStart, lengthAt - bodyStart + (-lengthRead).toInt())
        var i = lengthAt + VariableByteInteger.lengthOf(lengthRead)
        val blockEnd = i + VariableByteInteger.valueOf(lengthRead)
        if (blockEnd > end) mismatch(type, WireField.PropertyLength, end - bodyStart, blockEnd - bodyStart)
        // Past here a property overruns the block: counted from the block's first byte, against its Property Length.
        val at = i
        var seen = 0L
        var hasAuthData = false
        var hasAuthMethod = false
        while (i < blockEnd) {
            val idRead = VariableByteInteger.read(input, i, blockEnd, WireField.PropertyIdentifier)
            if (idRead < 0) mismatch(type, WireField.PropertyIdentifier, blockEnd - at, blockEnd - at + 1)
            val id = VariableByteInteger.valueOf(idRead)
            i += VariableByteInteger.lengthOf(idRead)
            val kind = Prop.kind(id)
            if (kind == 0) throw MqttDecodeException(DecodeFailure.UnknownProperty(id))
            if (!Prop.allowed(id, host)) throw MqttDecodeException(DecodeFailure.PropertyNotAllowed(type, id))
            val repeatable = id == Prop.USER_PROPERTY || (id == Prop.SUBSCRIPTION_ID && host == Host.Publish)
            if (!repeatable) {
                val bit = 1L shl id
                if (seen and bit != 0L) throw MqttDecodeException(DecodeFailure.DuplicateProperty(id))
                seen = seen or bit
            }
            val field = Prop.field(id)
            when (kind) {
                Prop.BYTE -> {
                    need(i, 1, blockEnd, type, field, at)
                    val v = input[i].toInt() and 0xFF
                    i += 1
                    if (v > 1) throw MqttDecodeException(DecodeFailure.InvalidPropertyValue(id, v.toLong()))
                    sink.scalar(id, v.toLong())
                }
                Prop.TWO -> {
                    need(i, 2, blockEnd, type, field, at)
                    val v = input.getUnsignedShort(i).toInt()
                    i += 2
                    if (v == 0 && (id == Prop.RECEIVE_MAXIMUM || id == Prop.TOPIC_ALIAS)) {
                        throw MqttDecodeException(DecodeFailure.InvalidPropertyValue(id, 0))
                    }
                    sink.scalar(id, v.toLong())
                }
                Prop.FOUR -> {
                    need(i, 4, blockEnd, type, field, at)
                    val v = input.getInt(i).toLong() and 0xFFFF_FFFFL
                    i += 4
                    if (v == 0L && id == Prop.MAXIMUM_PACKET_SIZE) throw MqttDecodeException(DecodeFailure.InvalidPropertyValue(id, 0))
                    sink.scalar(id, v)
                }
                Prop.VBI -> {
                    val r = VariableByteInteger.read(input, i, blockEnd, field)
                    if (r < 0) mismatch(type, field, blockEnd - at, blockEnd - at + 1)
                    i += VariableByteInteger.lengthOf(r)
                    val v = VariableByteInteger.valueOf(r)
                    if (v == 0) throw MqttDecodeException(DecodeFailure.InvalidPropertyValue(id, 0))
                    sink.scalar(id, v.toLong())
                }
                Prop.TEXT -> {
                    val length = lengthPrefix(input, i, blockEnd, type, field, at)
                    i += 2
                    val kindOfText = if (id == Prop.RESPONSE_TOPIC) TextKind.TopicName else TextKind.Plain
                    MqttText.validate(input, i, length, field, kindOfText)
                    sink.text(id, input, i, length)
                    i += length
                    if (id == Prop.AUTH_METHOD) hasAuthMethod = true
                }
                Prop.BINARY -> {
                    val length = lengthPrefix(input, i, blockEnd, type, field, at)
                    i += 2
                    sink.binary(id, input, i, length)
                    i += length
                    if (id == Prop.AUTH_DATA) hasAuthData = true
                }
                else -> {
                    val nameLength = lengthPrefix(input, i, blockEnd, type, WireField.UserPropertyName, at)
                    val nameStart = i + 2
                    MqttText.validate(input, nameStart, nameLength, WireField.UserPropertyName, TextKind.Plain)
                    i = nameStart + nameLength
                    val valueLength = lengthPrefix(input, i, blockEnd, type, WireField.UserPropertyValue, at)
                    val valueStart = i + 2
                    MqttText.validate(input, valueStart, valueLength, WireField.UserPropertyValue, TextKind.Plain)
                    i = valueStart + valueLength
                    sink.pair(input, nameStart, nameLength, valueStart, valueLength)
                }
            }
        }
        if (hasAuthData && !hasAuthMethod) throw MqttDecodeException(DecodeFailure.AuthenticationDataWithoutMethod)
        return blockEnd
    }

    private fun lengthPrefix(
        input: ReadBuffer,
        i: Int,
        end: Int,
        type: PacketType,
        field: WireField,
        at: Int,
    ): Int {
        need(i, 2, end, type, field, at)
        val length = input.getUnsignedShort(i).toInt()
        need(i + 2, length, end, type, field, at)
        return length
    }

    private fun need(
        i: Int,
        n: Int,
        end: Int,
        type: PacketType,
        field: WireField,
        at: Int,
    ) {
        if (i + n > end) mismatch(type, field, end - at, i + n - at)
    }

    private fun mismatch(
        type: PacketType,
        field: WireField,
        declared: Int,
        consumed: Int,
    ): Nothing = throw MqttDecodeException(DecodeFailure.LengthMismatch(type, field, declared, consumed))
}

/**
 * Sizes, then writes, one property block. Each call answers the bytes it adds; with a null `out`
 * it only counts. A value class over the buffer, so neither pass allocates.
 */
@JvmInline
internal value class PropertyWriter internal constructor(
    private val out: WriteBuffer?,
) {
    fun byte(
        id: Int,
        value: Int,
    ): Int {
        out?.run {
            writeByte(id.toByte())
            writeByte(value.toByte())
        }
        return 2
    }

    fun two(
        id: Int,
        value: Int,
    ): Int {
        out?.run {
            writeByte(id.toByte())
            writeShort(value.toShort())
        }
        return 3
    }

    fun four(
        id: Int,
        value: Long,
    ): Int {
        out?.run {
            writeByte(id.toByte())
            writeInt(value.toInt())
        }
        return 5
    }

    fun vbi(
        id: Int,
        value: Int,
    ): Int {
        out?.run {
            writeByte(id.toByte())
            VariableByteInteger.write(this, value)
        }
        return 1 + VariableByteInteger.size(value)
    }

    fun text(
        id: Int,
        text: String,
        kind: TextKind,
    ): Int {
        val size = MqttText.size(text, Prop.field(id), kind)
        out?.run {
            writeByte(id.toByte())
            MqttText.write(this, text, size)
        }
        return 3 + size
    }

    fun text(
        id: Int,
        property: TextProperty,
        kind: TextKind,
    ): Int = if (property is TextProperty.Present) text(id, property.text, kind) else 0

    fun binary(
        id: Int,
        property: BinaryProperty,
    ): Int {
        if (property !is BinaryProperty.Present) return 0
        val size = MqttText.binarySize(property.bytes, Prop.field(id))
        out?.run {
            writeByte(id.toByte())
            MqttText.writeBinary(this, property.bytes)
        }
        return 3 + size
    }

    fun user(properties: UserProperties): Int {
        var bytes = 0
        for (k in 0 until properties.size) {
            val name = MqttText.size(properties.name(k), WireField.UserPropertyName, TextKind.Plain)
            val value = MqttText.size(properties.value(k), WireField.UserPropertyValue, TextKind.Plain)
            bytes += 5 + name + value
            out?.run {
                writeByte(Prop.USER_PROPERTY.toByte())
                MqttText.write(this, properties.name(k), name)
                MqttText.write(this, properties.value(k), value)
            }
        }
        return bytes
    }

    fun authentication(authentication: Authentication): Int =
        if (authentication is Authentication.Method) {
            text(Prop.AUTH_METHOD, authentication.method, TextKind.Plain) + binary(Prop.AUTH_DATA, authentication.data)
        } else {
            0
        }

    fun interval(
        id: Int,
        interval: Interval,
    ): Int = interval.fold({ 0 }, { four(id, it) })

    companion object {
        /** Content bytes of the block [write] writes, without its length prefix. */
        inline fun size(write: PropertyWriter.() -> Int): Int = PropertyWriter(null).write()

        /** Writes the length prefix ([contentBytes] from [size]) and the block. */
        inline fun write(
            out: WriteBuffer,
            contentBytes: Int,
            write: PropertyWriter.() -> Int,
        ) {
            VariableByteInteger.write(out, contentBytes)
            PropertyWriter(out).write()
        }

        /** Bytes on the wire for a block of [contentBytes]: the length prefix and the content. */
        fun blockBytes(contentBytes: Int): Int = VariableByteInteger.size(contentBytes) + contentBytes
    }
}

/** Collects the user properties and the reason string most blocks share. */
internal open class CommonSink : PropertySink {
    var names: ArrayList<String>? = null
    var values: ArrayList<String>? = null
    var reasonString: TextProperty = TextProperty.Absent

    override fun pair(
        input: ReadBuffer,
        nameStart: Int,
        nameLength: Int,
        valueStart: Int,
        valueLength: Int,
    ) {
        val n = names ?: ArrayList<String>().also { names = it }
        val v = values ?: ArrayList<String>().also { values = it }
        n.add(MqttText.read(input, nameStart, nameLength))
        v.add(MqttText.read(input, valueStart, valueLength))
    }

    override fun text(
        id: Int,
        input: ReadBuffer,
        start: Int,
        length: Int,
    ) {
        if (id == Prop.REASON_STRING) reasonString = TextProperty.Present(MqttText.read(input, start, length))
    }

    fun userProperties(): UserProperties {
        val n = names ?: return UserProperties.Empty
        return UserProperties.of(n, values!!)
    }
}
