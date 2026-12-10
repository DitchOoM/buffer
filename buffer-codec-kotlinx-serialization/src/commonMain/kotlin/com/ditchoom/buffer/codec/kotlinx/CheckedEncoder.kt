@file:OptIn(ExperimentalSerializationApi::class, InternalSerializationApi::class, SealedSerializationApi::class)

package com.ditchoom.buffer.codec.kotlinx

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.InternalSerializationApi
import kotlinx.serialization.SealedSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.internal.AbstractPolymorphicSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.modules.SerializersModule

/**
 * A [JsonEncoder] over kotlinx-serialization's streaming JSON encoder that passes every string it is
 * given through [surrogates] on the way in: values, map keys, characters and [JsonElement] trees.
 * Everything else, including the structure the delegate writes, is forwarded as it is.
 *
 * It is both the [Encoder] a serializer is handed and the [CompositeEncoder] `beginStructure`
 * returns (as [JsonEncoder] already is), and it is a [JsonEncoder] so serializers that cast to one
 * keep working. Every serializer that reaches the delegate through an `encodeSerializable*` call is
 * wrapped by [checkedBy] first, because the delegate would otherwise hand its own, unwrapped,
 * encoder to it. A polymorphic serializer cannot be wrapped and fails with [PolymorphicValueException].
 *
 * Names a serializer's descriptor supplies (properties, serial names, enum constants) are not checked:
 * they are the developer's, not the value's.
 */
internal class CheckedEncoder(
    private val delegate: JsonEncoder,
    private val surrogates: Surrogates,
) : JsonEncoder {
    // The last serializer wrapped, so a list of one element type wraps its serializer once.
    private var lastSerializer: SerializationStrategy<*>? = null
    private var lastChecked: SerializationStrategy<*>? = null

    fun wraps(encoder: JsonEncoder): Boolean = encoder === delegate

    override val json: Json get() = delegate.json
    override val serializersModule: SerializersModule get() = delegate.serializersModule

    override fun encodeJsonElement(element: JsonElement) = delegate.encodeJsonElement(surrogates.checked(element))

    override fun encodeString(value: String) = delegate.encodeString(surrogates.checked(value))

    override fun encodeChar(value: Char) = delegate.encodeChar(surrogates.checked(value))

    override fun encodeStringElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: String,
    ) = delegate.encodeStringElement(descriptor, index, surrogates.checked(value))

    override fun encodeCharElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Char,
    ) = delegate.encodeCharElement(descriptor, index, surrogates.checked(value))

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder = wrapped(delegate.beginStructure(descriptor))

    override fun beginCollection(
        descriptor: SerialDescriptor,
        collectionSize: Int,
    ): CompositeEncoder = wrapped(delegate.beginCollection(descriptor, collectionSize))

    override fun encodeInline(descriptor: SerialDescriptor): Encoder = wrapped(delegate.encodeInline(descriptor))

    override fun encodeInlineElement(
        descriptor: SerialDescriptor,
        index: Int,
    ): Encoder = wrapped(delegate.encodeInlineElement(descriptor, index))

    override fun <T> encodeSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T,
    ) = delegate.encodeSerializableValue(checkedStrategy(serializer), value)

    override fun <T : Any> encodeNullableSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T?,
    ) = delegate.encodeNullableSerializableValue(checkedStrategy(serializer), value)

    override fun <T> encodeSerializableElement(
        descriptor: SerialDescriptor,
        index: Int,
        serializer: SerializationStrategy<T>,
        value: T,
    ) {
        if (serializer === String.serializer()) {
            // The built-in String serializer is `encodeString`: the common case, with nothing to wrap.
            encodeStringElement(descriptor, index, value as String)
        } else {
            delegate.encodeSerializableElement(descriptor, index, checkedStrategy(serializer), value)
        }
    }

    override fun <T : Any> encodeNullableSerializableElement(
        descriptor: SerialDescriptor,
        index: Int,
        serializer: SerializationStrategy<T>,
        value: T?,
    ) = delegate.encodeNullableSerializableElement(descriptor, index, checkedStrategy(serializer), value)

    override fun endStructure(descriptor: SerialDescriptor) = delegate.endStructure(descriptor)

    override fun shouldEncodeElementDefault(
        descriptor: SerialDescriptor,
        index: Int,
    ): Boolean = delegate.shouldEncodeElementDefault(descriptor, index)

    override fun encodeNotNullMark() = delegate.encodeNotNullMark()

    override fun encodeNull() = delegate.encodeNull()

    override fun encodeBoolean(value: Boolean) = delegate.encodeBoolean(value)

    override fun encodeByte(value: Byte) = delegate.encodeByte(value)

    override fun encodeShort(value: Short) = delegate.encodeShort(value)

    override fun encodeInt(value: Int) = delegate.encodeInt(value)

    override fun encodeLong(value: Long) = delegate.encodeLong(value)

    override fun encodeFloat(value: Float) = delegate.encodeFloat(value)

    override fun encodeDouble(value: Double) = delegate.encodeDouble(value)

    override fun encodeEnum(
        enumDescriptor: SerialDescriptor,
        index: Int,
    ) = delegate.encodeEnum(enumDescriptor, index)

    override fun encodeBooleanElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Boolean,
    ) = delegate.encodeBooleanElement(descriptor, index, value)

    override fun encodeByteElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Byte,
    ) = delegate.encodeByteElement(descriptor, index, value)

    override fun encodeShortElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Short,
    ) = delegate.encodeShortElement(descriptor, index, value)

    override fun encodeIntElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Int,
    ) = delegate.encodeIntElement(descriptor, index, value)

    override fun encodeLongElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Long,
    ) = delegate.encodeLongElement(descriptor, index, value)

    override fun encodeFloatElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Float,
    ) = delegate.encodeFloatElement(descriptor, index, value)

    override fun encodeDoubleElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Double,
    ) = delegate.encodeDoubleElement(descriptor, index, value)

    /**
     * [next] as this wrapper's rule sees it: this wrapper when it is the delegate itself. The streaming
     * JSON encoder is its own composite and inline encoder, or hands back another [JsonEncoder].
     */
    private fun wrapped(next: Any): CheckedEncoder =
        when {
            next === delegate -> this
            next is JsonEncoder -> CheckedEncoder(next, surrogates)
            else -> throw SerializationException("kotlinx-serialization's JSON encoder returned ${next::class}, not a JsonEncoder")
        }

    @Suppress("UNCHECKED_CAST")
    private fun <T> checkedStrategy(serializer: SerializationStrategy<T>): SerializationStrategy<T> {
        if (serializer !== lastSerializer) {
            lastSerializer = serializer
            lastChecked = serializer.checkedBy(surrogates)
        }
        return lastChecked as SerializationStrategy<T>
    }
}

/**
 * This serializer with every encoder it is given wrapped in a [CheckedEncoder] over [surrogates].
 *
 * A polymorphic or sealed serializer cannot be wrapped: [Json] recognises it by type to write the
 * class discriminator, and picks the subtype's serializer, and with it the encoder the subtype's
 * strings go through, itself. It fails with [PolymorphicValueException] instead.
 */
internal fun <T> SerializationStrategy<T>.checkedBy(surrogates: Surrogates): SerializationStrategy<T> {
    if (this is AbstractPolymorphicSerializer<*>) throw PolymorphicValueException(descriptor.serialName)
    return CheckedSerializer(this, surrogates)
}

/**
 * The value being encoded is polymorphic ([serialName] is its base type), so its strings cannot be
 * checked as kotlinx-serialization streams them; the document has to be built as a `String` first.
 */
internal class PolymorphicValueException(
    val serialName: String,
) : RuntimeException("$serialName is polymorphic")

private class CheckedSerializer<T>(
    private val inner: SerializationStrategy<T>,
    private val surrogates: Surrogates,
) : SerializationStrategy<T> {
    // One encoder wraps the delegate for every element of a list, not one per element.
    private var lastEncoder: CheckedEncoder? = null

    override val descriptor: SerialDescriptor get() = inner.descriptor

    override fun serialize(
        encoder: Encoder,
        value: T,
    ) {
        inner.serialize(encoderFor(encoder as JsonEncoder), value)
    }

    private fun encoderFor(delegate: JsonEncoder): CheckedEncoder {
        val last = lastEncoder
        if (last != null && last.wraps(delegate)) return last
        return CheckedEncoder(delegate, surrogates).also { lastEncoder = it }
    }
}
