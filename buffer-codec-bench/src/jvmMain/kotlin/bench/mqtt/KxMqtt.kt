package bench.mqtt

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeBytes
import com.ditchoom.buffer.writeText
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialInfo
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.ByteArraySerializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.AbstractDecoder
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.modules.EmptySerializersModule
import kotlinx.serialization.modules.SerializersModule

/**
 * The generic-decoder approach: kotlinx.serialization with a minimal custom binary format
 * (big-endian scalars, u16-length-prefixed UTF-8 strings and byte arrays, `@Rest` byte array =
 * the rest of the frame). MQTT framing (fixed header + remaining length) and type dispatch stay
 * hand-written around it, as they would in any real kotlinx-based MQTT codec: the format has no
 * notion of a var-int frame or a flag-conditional field.
 */
@OptIn(ExperimentalSerializationApi::class)
@SerialInfo
@Target(AnnotationTarget.PROPERTY)
annotation class Rest

@Serializable
class KxPublish(
    val topic: String,
    val packetId: Short,
    @Rest val payload: ByteArray,
)

@Serializable
class KxPubAck(
    val packetId: Short,
)

/** CONNECT with every optional field present: the format cannot express flag-conditional fields. */
@Serializable
class KxConnect(
    val protocolName: String,
    val level: Byte,
    val flags: Byte,
    val keepAlive: Short,
    val clientId: String,
    val willTopic: String,
    val willPayload: ByteArray,
    val username: String,
    val password: ByteArray,
)

@OptIn(ExperimentalSerializationApi::class)
class BufDecoder(
    private val b: ReadBuffer,
) : AbstractDecoder() {
    private var index = 0
    private var rest = false

    override val serializersModule: SerializersModule = EmptySerializersModule()

    override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
        if (index == descriptor.elementsCount) return CompositeDecoder.DECODE_DONE
        rest = isRest(descriptor, index)
        return index++
    }

    override fun decodeSequentially(): Boolean = false

    override fun decodeByte(): Byte = b.readByte()

    override fun decodeShort(): Short = b.readShort()

    override fun decodeInt(): Int = b.readInt()

    override fun decodeLong(): Long = b.readLong()

    override fun decodeString(): String = b.readText(b.readShort().toInt() and 0xFFFF, Utf8.Strict)

    @Suppress("UNCHECKED_CAST")
    override fun <T> decodeSerializableValue(
        deserializer: DeserializationStrategy<T>,
        previousValue: T?,
    ): T {
        if (deserializer.descriptor == BYTES) {
            val n = if (rest) b.remaining() else b.readShort().toInt() and 0xFFFF
            return b.readByteArray(n) as T
        }
        return super.decodeSerializableValue(deserializer, previousValue)
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder = if (index == 0) this else BufDecoder(b)
}

@OptIn(ExperimentalSerializationApi::class)
class BufEncoder(
    private val b: WriteBuffer,
) : AbstractEncoder() {
    private var rest = false
    override val serializersModule: SerializersModule = EmptySerializersModule()

    override fun encodeElement(
        descriptor: SerialDescriptor,
        index: Int,
    ): Boolean {
        rest = isRest(descriptor, index)
        return true
    }

    override fun encodeByte(value: Byte) {
        b.writeByte(value)
    }

    override fun encodeShort(value: Short) {
        b.writeShort(value)
    }

    override fun encodeInt(value: Int) {
        b.writeInt(value)
    }

    override fun encodeLong(value: Long) {
        b.writeLong(value)
    }

    override fun encodeString(value: String) {
        val at = b.position()
        b.writeShort(0)
        b.writeText(value, Utf8.Strict)
        val end = b.position()
        b.position(at)
        b.writeShort((end - at - 2).toShort())
        b.position(end)
    }

    override fun <T> encodeSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T,
    ) {
        if (serializer.descriptor == BYTES) {
            val bytes = value as ByteArray
            if (!rest) b.writeShort(bytes.size.toShort())
            b.writeBytes(bytes)
            return
        }
        super.encodeSerializableValue(serializer, value)
    }
}

private val BYTES: SerialDescriptor = ByteArraySerializer().descriptor

@OptIn(ExperimentalSerializationApi::class)
private fun isRest(
    descriptor: SerialDescriptor,
    index: Int,
): Boolean {
    val a = descriptor.getElementAnnotations(index)
    for (i in a.indices) if (a[i] is Rest) return true
    return false
}

/** Hand-written MQTT framing around the kotlinx body format. */
object KxMqtt {
    /** Body scratch for encode: the remaining length must be known before the body is written. */
    private val scratch: PlatformBuffer = BufferFactory.managed().allocate((64 * 1024).bytes)

    fun decode(b: ReadBuffer): Any {
        val h = b.readByte().toInt() and 0xFF
        val len = HandMqtt.readRemainingLength(b)
        val lim = b.limit()
        b.setLimit(b.position() + len)
        try {
            val d = BufDecoder(b)
            return when (h ushr 4) {
                3 -> d.decodeSerializableValue(KxPublish.serializer())
                4 -> d.decodeSerializableValue(KxPubAck.serializer())
                1 -> d.decodeSerializableValue(KxConnect.serializer())
                else -> error("type ${h ushr 4}")
            }
        } finally {
            b.setLimit(lim)
        }
    }

    fun <T> encode(
        header: Int,
        serializer: KSerializer<T>,
        value: T,
        out: WriteBuffer,
    ) {
        val s = scratch
        s.resetForWrite()
        BufEncoder(s).encodeSerializableValue(serializer, value)
        val len = s.position()
        out.writeByte(header.toByte())
        HandMqtt.writeRemainingLength(out, len)
        s.setLimit(len)
        s.position(0)
        out.write(s)
    }
}
