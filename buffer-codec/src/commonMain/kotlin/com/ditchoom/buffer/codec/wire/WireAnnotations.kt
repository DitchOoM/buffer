package com.ditchoom.buffer.codec.wire

import kotlin.reflect.KClass

/*
 * Lent-head schemas. A schema is an `internal interface` that describes the wire; the processor
 * emits the public types (a value-class head, a codec object, owned classes, tag-block classes)
 * and every byte of their bodies. Rules that span two or more fields stay hand-written in a
 * [Check] hook.
 *
 * A value type carried by a field has a structural contract: the members below, on the
 * [WireContract] object declared for it beside the schemas (called by name from generated code, so
 * the compiler checks them). They are not generic interfaces: an override of a generic
 * `fromWire(raw): T` returns a boxed value class on the JVM.
 *
 * - [FlagBits] field `T`: `fromWire(bits: Int): T`, `toWire(value: T): Int`, optional
 *   `accepts(bits: Int): Boolean`. Bits are passed in place (masked, not shifted).
 * - A [FlagBits] field that is a [CarriedBy] carrier: `fromWire(bits: Int, carried: Int): T`,
 *   `toWire(value: T): Int`, `carries(bits: Int): Boolean`, `carried(value: T): Int`, optional
 *   `accepts(bits: Int): Boolean`.
 * - `@WireBytes` scalar field `T` (1, 2 or 4 bytes): `fromWire(raw: Int): T`, `toWire(value: T): Int`,
 *   optional `accepts(raw: Int): Boolean` (refused through `DecodeFailures.invalidValue`); a [Tail]
 *   field also `Default: T`.
 * - A `@When("field.property")` field `T` (prefixed text or bytes): `Absent: T`, `fromWire(text:
 *   String)` or `fromWire(bytes: ReadBuffer)`, and `fold(value, absent, present)`. The property is a
 *   `Boolean` of an earlier `@WireBytes` scalar's or [FlagBits] field's type; encode refuses a value
 *   that disagrees with it (`EncodeFailures.conditionMismatch`). A [TagBlock] field may be `@When`
 *   too: absent, it reads as the empty block.
 * - `@RemainingBytes` list, the last field: `List<T>` of a `@WireBytes` scalar `T` (its contract
 *   above), or `List<XWire>` of an entry schema `XWire` (an interface of scalars and prefixed fields,
 *   which generates the owned `X` and the lent view `XHead`; a [Check] on it sees each entry once its
 *   bounds and text are checked). The head walks it in place with an inline `forEachX`; the owned
 *   shape holds a `List`. [NonZero] refuses an empty list both ways.
 * - [Tag] scalar value `T` (U8/U16/Vbi take `Int`, U32 takes `Long`): `Absent: T`,
 *   `fromWire(raw): T`, `fold(value: T, absent: () -> R, present: (raw) -> R): R`, optional
 *   `accepts(raw): Boolean`. Text and binary tags the same with `String` / `ReadBuffer`.
 * - [Repeated] Vbi tag: `Empty`, `fromWire(values: IntArray)`; the value type's own `size` and
 *   `get(index)`.
 * - [Repeated] text-pair tag: `Empty`, `fromWire(names: List<String>, values: List<String>)`; the
 *   value type's own `size`, `name(index)`, `value(index)`.
 *
 * Every annotation on a lent field is read or refused at compile time: none is ignored.
 */

/**
 * The wire contract of the value type [of]: an `internal object` beside the schemas holding the
 * members listed above. It reaches the type only through what the type already gives its codec (an
 * opt-in or module-internal entry point), so an unchecked `fromWire` or a raw `toWire` never joins
 * the type's public API. A public contract, two for one type, or a field type with none is a compile
 * error.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class WireContract(
    val of: KClass<*>,
)

/**
 * A family of packets framed as `[type << 4 | flags][variable byte integer length][body]` (the
 * MQTT shape; other frame shapes come later). Generates the object [name] with `peek`,
 * `peekHeader`, `totalBytes`, `requireRoom` and `writeHeader`.
 *
 * @param messages the enum naming each packet in failures; every [Packet.message] is one of it.
 * @param fields the enum naming each field in failures; every [Field.name] is one of it.
 * @param failures an `object` implementing [DecodeFailures] over [messages] and [fields].
 * @param encodeFailures an `object` implementing [EncodeFailures] over [messages] and [fields].
 * @param lengthField the [fields] entry naming the frame length in failures.
 * @param maxLength the largest body length the frame carries.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Frame(
    val name: String,
    val messages: KClass<out Enum<*>>,
    val fields: KClass<out Enum<*>>,
    val failures: KClass<*>,
    val encodeFailures: KClass<*>,
    val lengthField: String,
    val maxLength: Int = Vbi.MAX_VALUE,
)

/** The output a [Packet] schema generates. */
enum class Shape {
    /** A value class over an `Int` or `Long` read in place, plus a codec object. */
    Head,

    /** A final class holding decoded values; the shared default instance decodes with no allocation. */
    Owned,
}

/**
 * A packet of the [Frame] root [of], with type nibble [type]. [name] is the generated codec object
 * (or owned class); [message] names the packet in failures; [flags] is the low nibble every
 * instance carries when the schema has no [FlagBits] field. Repeat it for packets sharing one body;
 * [Kinds] then names the enum.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
@Repeatable
annotation class Packet(
    val of: KClass<*>,
    val type: Int,
    val name: String,
    val message: String,
    val flags: Int = 0,
    val shape: Shape = Shape.Head,
    val head: String = "",
    val defaultName: String = "Default",
)

/** For a schema with several [Packet]s: the generated enum [name] and its head [head]. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Kinds(
    val name: String,
    val head: String,
)

/** Bits of the first byte's low nibble, from bit [from] for [width] bits, passed in place. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class FlagBits(
    val from: Int,
    val width: Int,
)

/** A region read in place: the head lends it (`withX`) and copies it only on request (`x(input)`). */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Lent

/** Marks a [Lent] text field's type. Encode takes a `String`. */
interface LentText

/** Marks a [Lent] bytes field's type. Encode takes a `ReadBuffer`, written without moving it. */
interface LentBytes

/**
 * UTF-8 text, well-formed and without surrogates. Characters of [encodingForbids] are refused in
 * the same pass (the first problem in byte order wins); characters of [forbids] in a second pass
 * after the whole field is well-formed. Both hold ASCII characters below 64 only.
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Text(
    val encodingForbids: String = "",
    val forbids: String = "",
)

/** The entry of [Frame.fields] naming this field in failures. Defaults to the capitalised property name. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Field(
    val name: String,
)

/** Present when the [FlagBits] field [carrier] says so; its value travels inside the carrier. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class CarriedBy(
    val carrier: String,
)

/** Zero is refused on decode. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class NonZero

/**
 * May be missing at the end of the body, meaning its type's `Default`. Encode drops the longest
 * suffix of defaults. Fields sharing a non-zero [group] are present or absent together.
 */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Tail(
    val group: Int = 0,
)

/**
 * A rule across fields. [hook] is an `object` with `decode(input: ReadBuffer, head: <Head>)`, run
 * at the end of `head()` (an owned shape passes its value), and `encode(...)`, whose parameters name
 * schema fields (`x` for a value, `xBytes` for a text field's computed size), run once those sizes
 * are known and before anything is written. On a [TagBlock]: `decode(present: Long)`, bit `id` set
 * per non-[Repeated] tag seen, and `encode(block)`.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class Check(
    val hook: KClass<*>,
)

/**
 * A tag-length-value block of the [Frame] root [of]: a [Vbi] byte length, then tags, each a
 * [Vbi] identifier and a value of its [TagKind]. Generates the owned class [name] (empty
 * instance [empty]). A tag known to another block of the same root is refused as not allowed; one
 * known to none as unknown.
 *
 * @param tagField the [Frame.fields] entry for a tag whose [Tag.field] is empty.
 * @param lengthField the [Frame.fields] entry for the block length.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class TagBlock(
    val of: KClass<*>,
    val name: String,
    val tagField: String,
    val lengthField: String,
    val empty: String = "None",
)

/** The tags of root [of] that no generated block holds yet; members carry [Tag] only. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class TagSpace(
    val of: KClass<*>,
)

/** How a tag's value is written. */
enum class TagKind { U8, U16, U32, Vbi, Text, Binary, TextPair }

/** A tag [id] of [kind]. [field] names it in failures; a [TagKind.TextPair] names its value [pairValueField]. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Tag(
    val id: Int,
    val kind: TagKind,
    val field: String = "",
    val pairValueField: String = "",
)

/** The tag may appear more than once in this block. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Repeated

/** Every head carrying this block gets an allocation-free `x(input)` that finds the tag in place. */
@Target(AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.SOURCE)
annotation class Find
