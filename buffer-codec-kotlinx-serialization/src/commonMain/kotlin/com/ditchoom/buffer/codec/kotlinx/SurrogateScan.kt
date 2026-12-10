@file:OptIn(ExperimentalSerializationApi::class, SealedSerializationApi::class)

package com.ditchoom.buffer.codec.kotlinx

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SealedSerializationApi
import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.descriptors.PolymorphicKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.encoding.CompositeEncoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonEncoder
import kotlinx.serialization.modules.SerializersModule

/**
 * An encoder that writes nothing and fails on the first unpaired surrogate it is given
 * ([Surrogates.Reject]): a value is walked with `serializer.serialize(SurrogateScan(json), value)`
 * and every string, map key, character and [JsonElement] it holds is checked.
 *
 * It is not kotlinx-serialization's streaming JSON encoder, so a polymorphic or sealed serializer
 * takes its generic path through it (the structure, the discriminator string, then the subtype's
 * serializer with this encoder), which is what makes the subtype's strings visible. It is a
 * [JsonEncoder] so serializers that cast to one keep working. It is its own composite and inline
 * encoder, so a scan allocates nothing for text that is well-formed.
 */
internal class SurrogateScan(
    override val json: Json,
) : JsonEncoder {
    override val serializersModule: SerializersModule get() = json.serializersModule

    override fun encodeJsonElement(element: JsonElement) {
        Surrogates.Reject.checked(element)
    }

    override fun encodeString(value: String) {
        Surrogates.Reject.checked(value)
    }

    override fun encodeChar(value: Char) {
        Surrogates.Reject.checked(value)
    }

    override fun encodeStringElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: String,
    ) {
        Surrogates.Reject.checked(value)
    }

    override fun encodeCharElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Char,
    ) {
        Surrogates.Reject.checked(value)
    }

    override fun beginStructure(descriptor: SerialDescriptor): CompositeEncoder = this

    override fun beginCollection(
        descriptor: SerialDescriptor,
        collectionSize: Int,
    ): CompositeEncoder = this

    override fun encodeInline(descriptor: SerialDescriptor): Encoder = this

    override fun encodeInlineElement(
        descriptor: SerialDescriptor,
        index: Int,
    ): Encoder = this

    override fun <T> encodeSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T,
    ) = serializer.serialize(this, value)

    override fun <T : Any> encodeNullableSerializableValue(
        serializer: SerializationStrategy<T>,
        value: T?,
    ) {
        if (value != null) serializer.serialize(this, value)
    }

    override fun <T> encodeSerializableElement(
        descriptor: SerialDescriptor,
        index: Int,
        serializer: SerializationStrategy<T>,
        value: T,
    ) = serializer.serialize(this, value)

    override fun <T : Any> encodeNullableSerializableElement(
        descriptor: SerialDescriptor,
        index: Int,
        serializer: SerializationStrategy<T>,
        value: T?,
    ) {
        if (value != null) serializer.serialize(this, value)
    }

    override fun endStructure(descriptor: SerialDescriptor) = Unit

    override fun encodeNotNullMark() = Unit

    override fun encodeNull() = Unit

    override fun encodeBoolean(value: Boolean) = Unit

    override fun encodeByte(value: Byte) = Unit

    override fun encodeShort(value: Short) = Unit

    override fun encodeInt(value: Int) = Unit

    override fun encodeLong(value: Long) = Unit

    override fun encodeFloat(value: Float) = Unit

    override fun encodeDouble(value: Double) = Unit

    override fun encodeEnum(
        enumDescriptor: SerialDescriptor,
        index: Int,
    ) = Unit

    override fun encodeBooleanElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Boolean,
    ) = Unit

    override fun encodeByteElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Byte,
    ) = Unit

    override fun encodeShortElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Short,
    ) = Unit

    override fun encodeIntElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Int,
    ) = Unit

    override fun encodeLongElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Long,
    ) = Unit

    override fun encodeFloatElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Float,
    ) = Unit

    override fun encodeDoubleElement(
        descriptor: SerialDescriptor,
        index: Int,
        value: Double,
    ) = Unit
}

/**
 * Whether a value of this type may hold a polymorphic or sealed value, or one whose serializer is
 * only known when it is encoded (contextual): anything kotlinx-serialization's streaming encoder
 * resolves to a subtype serializer, and its own encoder, by itself.
 */
internal fun SerialDescriptor.mayHoldPolymorphicValue(): Boolean = mayHoldPolymorphicValue(ArrayList())

private fun SerialDescriptor.mayHoldPolymorphicValue(seen: MutableList<SerialDescriptor>): Boolean {
    if (kind is PolymorphicKind || kind == SerialKind.CONTEXTUAL) return true
    if (seen.any { it === this }) return false
    seen.add(this)
    return (0 until elementsCount).any { getElementDescriptor(it).mayHoldPolymorphicValue(seen) }
}
