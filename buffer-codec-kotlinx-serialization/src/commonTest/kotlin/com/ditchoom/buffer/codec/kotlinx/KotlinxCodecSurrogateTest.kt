package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.FluentTextPolicy
import com.ditchoom.buffer.MalformedTextException
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.codec.test.CodecTextPolicyContract
import com.ditchoom.buffer.codec.test.RawDocument
import com.ditchoom.buffer.readString
import kotlinx.serialization.Contextual
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.modules.SerializersModule
import kotlin.jvm.JvmInline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

@Serializable
data class Plain(
    val s: String,
)

@Serializable
data class Listed(
    val l: List<String>,
)

@Serializable
data class Keyed(
    val m: Map<String, Int>,
)

@Serializable
data class Initial(
    val c: Char,
)

@JvmInline
@Serializable
value class Name(
    val v: String,
)

@Serializable
data class Wrapped(
    val name: Name,
)

@Serializable
sealed interface Shape

@Serializable
@SerialName("circle")
data class Circle(
    val label: String,
) : Shape

@Serializable
data class Drawing(
    val shape: Shape,
    val shapes: List<Shape> = emptyList(),
)

/** Claims to be a primitive, writes a sealed value: a polymorphic value no descriptor walk finds. */
@Serializable(with = HiddenSerializer::class)
data class Hidden(
    val v: Shape,
)

object HiddenSerializer : KSerializer<Hidden> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Hidden", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: Hidden,
    ) = encoder.encodeSerializableValue(HiddenShape.serializer(), HiddenShape(value.v))

    override fun deserialize(decoder: Decoder): Hidden = throw UnsupportedOperationException("encode only")
}

@Serializable
@SerialName("Hidden")
private class HiddenShape(
    val v: Shape,
)

@Serializable
data class Holder(
    val element: JsonElement,
)

@Serializable
data class Tag(
    val raw: String,
)

object TagSerializer : KSerializer<Tag> {
    override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("Tag", PrimitiveKind.STRING)

    override fun serialize(
        encoder: Encoder,
        value: Tag,
    ) = encoder.encodeString(value.raw)

    override fun deserialize(decoder: Decoder): Tag = Tag(decoder.decodeString())
}

@Serializable
data class Tagged(
    @Contextual val tag: Tag,
)

@Serializable
data class Nested(
    val inner: Plain,
    val optional: Plain? = null,
    val items: List<Plain> = emptyList(),
)

/**
 * [CodecTextPolicyContract] over [KotlinxCodec], at every place a string can sit in a JSON value, plus
 * what is specific to the adapter. An unpaired surrogate meets the codec's policy before kotlinx-io's
 * own UTF-8 encoder can turn it into `?`.
 */
class KotlinxCodecSurrogateTest {
    private val json = Json { serializersModule = SerializersModule { contextual(Tag::class, TagSerializer) } }
    private val replacement = "\uFFFD"

    private fun document(
        before: String,
        after: String,
    ): (IntArray) -> RawDocument =
        { content ->
            val head = before.encodeToByteArray()
            val tail = after.encodeToByteArray()
            val buffer = BufferFactory.Default.allocate((head.size + content.size + tail.size).bytes)
            head.forEach { buffer.writeByte(it) }
            content.forEach { buffer.writeByte(it.toByte()) }
            tail.forEach { buffer.writeByte(it) }
            buffer.resetForRead()
            RawDocument(buffer, head.size)
        }

    private inline fun <reified T> contract(
        name: String,
        noinline build: (String) -> T,
        noinline textOf: (T) -> String,
        before: String,
        after: String,
    ) = CodecTextPolicyContract(
        name,
        { policy: FluentTextPolicy -> json.codec<T>(policy) },
        build,
        textOf,
        document(before, after),
        segmentEdges = listOf(KOTLINX_IO_SEGMENT_BYTES),
    )

    @Test
    fun everyPlaceAStringCanSitHonoursThePolicy() {
        listOf(
            contract<Plain>("field", { Plain(it) }, { it.s }, """{"s":"""", """"}"""),
            contract<Keyed>(
                "map key",
                { Keyed(mapOf(it to 1, "other" to 2)) },
                { it.m.keys.first() },
                """{"m":{"""",
                """":1,"other":2}}""",
            ),
            contract<Listed>("list element", { Listed(listOf("x", it, "y")) }, { it.l[1] }, """{"l":["x","""", """","y"]}"""),
            contract<Wrapped>("inline value class", { Wrapped(Name(it)) }, { it.name.v }, """{"name":"""", """"}"""),
            contract<Nested>(
                "nested nullable",
                { Nested(Plain("a"), Plain(it)) },
                { it.optional!!.s },
                """{"inner":{"s":"a"},"optional":{"s":"""",
                """"}}""",
            ),
            contract<Drawing>(
                "sealed subtype field",
                { Drawing(Circle(it)) },
                { (it.shape as Circle).label },
                """{"shape":{"type":"circle","label":"""",
                """"}}""",
            ),
            contract<Holder>(
                "JsonElement value",
                { Holder(JsonObject(mapOf("k" to JsonPrimitive(it)))) },
                { ((it.element as JsonObject)["k"] as JsonPrimitive).content },
                """{"element":{"k":"""",
                """"}}""",
            ),
            contract<Holder>(
                "JsonElement key",
                { Holder(JsonObject(mapOf(it to JsonPrimitive(1)))) },
                { (it.element as JsonObject).keys.first() },
                """{"element":{"""",
                """":1}}""",
            ),
            contract<Tagged>("contextual serializer", { Tagged(Tag(it)) }, { it.tag.raw }, """{"tag":"""", """"}"""),
        ).forEach { it.verify() }
    }

    @Test
    fun strictReportsTheIndexWithinTheString() {
        val failure =
            assertFailsWith<KotlinxEncodeException> {
                Json.codec<Plain>(Utf8.Strict).encodeToPlatformBuffer(
                    Plain(
                        (
                            "ab" + Char(0xD800) +
                                "cd"
                        ),
                    ),
                )
            }
        assertEquals(2, assertIs<MalformedTextException.UnpairedSurrogate>(failure.cause).charIndex)
    }

    @Test
    fun lenientWritesExactlyEfBfBd() {
        val buffer = Json.codec<Plain>(Utf8.Lenient).encodeToPlatformBuffer(Plain(("a" + Char(0xD800) + "b" + Char(0xDC00))))
        val bytes = List(buffer.remaining()) { buffer.readByte().toInt() and 0xFF }
        val expected =
            """{"s":"a""".encodeToByteArray().map { it.toInt() } + listOf(0xEF, 0xBF, 0xBD, 'b'.code, 0xEF, 0xBF, 0xBD) +
                """"}""".encodeToByteArray().map { it.toInt() }
        assertEquals(expected, bytes)
    }

    @Test
    fun aLoneSurrogateCharacterIsJudgedLikeAStringOfOne() {
        for (unpaired in listOf('\uD800', '\uDC00')) {
            assertFailsWith<KotlinxEncodeException> { Json.codec<Initial>(Utf8.Strict).encodeToPlatformBuffer(Initial(unpaired)) }
            val lenient = Json.codec<Initial>(Utf8.Lenient)
            assertEquals(Initial('\uFFFD'), lenient.decode(lenient.encodeToPlatformBuffer(Initial(unpaired)), DecodeContext.Empty))
        }
    }

    @Test
    fun aBadStringInASubtypeFieldIsCaughtUnderStrictAndReplacedUnderLenient() {
        val bad = Drawing(Circle(("a" + Char(0xD800) + "b")), listOf(Circle("ok"), Circle(("c" + Char(0xDC00)))))
        val destination = BufferFactory.Default.allocate(256.bytes)
        val failure =
            assertFailsWith<KotlinxEncodeException> { Json.codec<Drawing>(Utf8.Strict).encode(destination, bad, EncodeContext.Empty) }
        assertIs<MalformedTextException.UnpairedSurrogate>(failure.cause)
        assertEquals(0, destination.position())
        val lenient = Json.codec<Drawing>(Utf8.Lenient)
        val buffer = lenient.encodeToPlatformBuffer(bad)
        val text = buffer.readString(buffer.remaining())
        assertEquals(
            """{"shape":{"type":"circle","label":"a${replacement}b"},"shapes":[{"type":"circle","label":"ok"},{"type":"circle","label":"c$replacement"}]}""",
            text,
        )
    }

    @Test
    fun aPolymorphicValueBehindAPrimitiveDescriptorIsStillChecked() {
        val strict = Json.codec<Hidden>(Utf8.Strict)
        val clean = strict.encodeToPlatformBuffer(Hidden(Circle("x")))
        assertEquals("""{"v":{"type":"circle","label":"x"}}""", clean.readString(clean.remaining()))
        repeat(2) {
            assertFailsWith<KotlinxEncodeException> { strict.encodeToPlatformBuffer(Hidden(Circle(("a" + Char(0xD800))))) }
        }
        val lenient = Json.codec<Hidden>(Utf8.Lenient)
        val replaced = lenient.encodeToPlatformBuffer(Hidden(Circle(("a" + Char(0xD800)))))
        assertEquals("""{"v":{"type":"circle","label":"a$replacement"}}""", replaced.readString(replaced.remaining()))
    }

    @Test
    fun aPolymorphicDocumentIsWrittenTheSameOnEveryEncode() {
        val codec = Json.codec<Drawing>(Utf8.Lenient)
        val drawing = Drawing(Circle("x"), listOf(Circle("y")))
        val first = codec.encodeToPlatformBuffer(drawing)
        val second = codec.encodeToPlatformBuffer(drawing)
        assertEquals(first.remaining(), second.remaining())
        assertEquals(drawing, codec.decode(first, DecodeContext.Empty))
        assertEquals("""{"shape":{"type":"circle","label":"x"},"shapes":[{"type":"circle","label":"y"}]}""".length, second.remaining())
    }

    @Test
    fun theScanChecksEveryStringAndKeyOfAJsonElementTree() {
        val clean = JsonObject(mapOf("k" to JsonArray(listOf(JsonPrimitive("v"), JsonPrimitive(1)))))
        Surrogates.check(clean)
        for (dirty in listOf(
            JsonObject(mapOf(("b" + Char(0xD800)) to JsonPrimitive("x"))),
            JsonObject(mapOf("c" to JsonArray(listOf(JsonPrimitive(("y" + Char(0xDC00))))))),
        )) {
            assertFailsWith<MalformedTextException.UnpairedSurrogate> { Surrogates.check(dirty) }
        }
    }

    private companion object {
        const val KOTLINX_IO_SEGMENT_BYTES = 8192
    }
}
