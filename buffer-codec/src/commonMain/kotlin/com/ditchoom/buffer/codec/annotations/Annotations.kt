package com.ditchoom.buffer.codec.annotations

/**
 * Marks a data class or sealed interface as a protocol message.
 * KSP will generate a `Codec` implementation for this type at compile time.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class SensorReading(
 *     val sensorId: UShort,  // 2 bytes
 *     val temperature: Int,  // 4 bytes
 * )
 * // Generates SensorReadingCodec with decode(), encode(), and sizeOf()
 * ```
 *
 * **Note:** Generated code appears after compilation (`./gradlew build`).
 * IDE features (autocomplete, navigation) for generated codecs require an initial build.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class ProtocolMessage(
    /**
     * Wire byte order for all multi-byte numeric fields in this message.
     * Defaults to [Endianness.Default] (use the buffer's byte order).
     *
     * On a sealed interface, variants inherit this value unless they override it.
     * Individual fields can further override with [WireOrder].
     */
    val wireOrder: Endianness = Endianness.Default,
)

/**
 * Specifies the discriminator value for a variant of a `@ProtocolMessage` sealed interface.
 *
 * The generated dispatch codec reads one byte, matches it against each variant's [value],
 * and delegates to the correct variant codec. On encode, [wire] is written as the type byte.
 *
 * **Simple dispatch** (no `@DispatchOn`): [value] is both the match value and the wire byte.
 * ```kotlin
 * @ProtocolMessage
 * sealed interface Command {
 *     @ProtocolMessage @PacketType(0x01)
 *     data class Ping(val timestamp: Long) : Command
 *
 *     @ProtocolMessage @PacketType(0x02)
 *     data class Echo(@LengthPrefixed val message: String) : Command
 * }
 * ```
 *
 * **Bit-packed dispatch** (with `@DispatchOn`): [value] is the extracted dispatch value,
 * [wire] is the raw byte written on encode.
 * ```kotlin
 * @DispatchOn(MqttFixedHeader::class)
 * sealed interface MqttPacket {
 *     @PacketType(value = 1, wire = 0x10)  // type=1, raw byte=0x10
 *     data class Connect(...) : MqttPacket
 *
 *     @PacketType(value = 6, wire = 0x62)  // type=6, raw byte=0x62 (flags=0x02)
 *     data class PubRel(...) : MqttPacket
 * }
 * ```
 *
 * @param value The discriminator value to match during decode (0-255).
 * @param wire The raw byte to write during encode. Defaults to -1, meaning use [value].
 *   Required when `@DispatchOn` extracts a different value than the raw wire byte.
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class PacketType(
    val value: Int,
    val wire: Int = -1,
)

/**
 * Length prefix encoding for [LengthPrefixed] fields.
 * All variants use big-endian (network) byte order.
 */
enum class LengthPrefix {
    /** 1 byte unsigned (max 255) */
    Byte,

    /** 2 bytes big-endian (default) */
    Short,

    /** 4 bytes big-endian */
    Int,
}

/**
 * Marks a length-prefixed field: prefix bytes carrying the value's wire size,
 * followed by the value's bytes. Default prefix width is 2-byte big-endian
 * (`UShort`).
 *
 * Accepted on:
 *   - `String` fields — the value is the field's UTF-8 bytes.
 *   - A `@JvmInline value class` over a single `String` (e.g.
 *     `value class UserId(val value: String)`) — encoded exactly like the
 *     `String` it wraps (see "Value class over String" below).
 *   - `@ProtocolMessage` data class fields — the value is the message body's
 *     wire bytes; encode emits the prefix carrying the body's `wireSize`,
 *     decode reads the prefix, bounds inner decode, restores the outer limit.
 *
 * ## Value class over String
 *
 * A field typed as a `@JvmInline value class` whose single constructor
 * parameter is a `String` encodes **byte-for-byte identically** to the same
 * field typed as a bare `String` — the generated codec wraps the decoded
 * `String` via the value class's primary constructor and unwraps it via that
 * property on encode. This lets id/newtype wrappers appear directly as codec
 * fields instead of forcing hand-written codecs:
 *
 * ```kotlin
 * @JvmInline value class UserId(val value: String)
 *
 * @ProtocolMessage
 * data class Session(
 *     @LengthPrefixed val user: UserId,   // wire-identical to @LengthPrefixed String
 * )
 * ```
 *
 * The wrapper is wire-insignificant: it is invisible in the codec schema, and
 * a field is freely interchangeable between `String` and a value class over
 * `String` without any wire change. All prefix widths and the `@When`-nullable
 * combination (`@When("flag") @LengthPrefixed val user: UserId?`) are
 * supported. The value class must **not** itself be `@ProtocolMessage` (such a
 * type has its own codec and routes to the nested-message path instead), and
 * `@WireBytes` / `@WireOrder` on its inner property are out of scope. The same
 * value-class-over-`String` support applies to [LengthFrom] and
 * [RemainingBytes] fields.
 *
 * For adjacent length carriers, prefer `@LengthPrefixed` over modeling the
 * length as a separate constructor parameter and a `@LengthFrom` reference —
 * a redundant length carrier is an impossible-state class (the prefix and
 * `body.wireSize()` independently encode the same quantity). `@LengthFrom`
 * is reserved for genuine remote-prefix uses (length carried in a non-
 * adjacent field).
 *
 * ```kotlin
 * @ProtocolMessage
 * data class GreetingMessage(
 *     @LengthPrefixed val name: String,                         // 2-byte prefix (default)
 *     @LengthPrefixed(LengthPrefix.Byte) val nickname: String,  // 1-byte prefix (max 255)
 *     @LengthPrefixed(LengthPrefix.Int) val bio: String,        // 4-byte prefix
 * )
 *
 * @ProtocolMessage
 * data class WavFmtBody(val audioFormat: UShort, /* ... */)
 *
 * @ProtocolMessage(wireOrder = Endianness.Little)
 * data class WavFmtChunk(
 *     val fourCC: UInt,
 *     @LengthPrefixed(LengthPrefix.Int) val body: WavFmtBody,   // 4-byte LE prefix carries body.wireSize
 * )
 * ```
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class LengthPrefixed(
    val prefix: LengthPrefix = LengthPrefix.Short,
)

/**
 * Marks a field that consumes the remaining bytes of the bounded buffer.
 *
 * Accepted on:
 *   - `String` — UTF-8 body consuming the rest of the buffer.
 *   - A `@JvmInline value class` over a single `String` — wire-identical to
 *     the `String` case, wrapping the trailing bytes in the value class. See
 *     the "Value class over String" section on [LengthPrefixed].
 *   - `List<T>` where `T` is a `@ProtocolMessage` data class — loop
 *     reads nested-message bodies until the bound is reached.
 *   - Typed binary payload via `@RemainingBytes @UseCodec(C::class) val: P`
 *     — the user codec consumes the bounded region in one call. Use this
 *     instead of a raw scalar list when the bytes are opaque (an image,
 *     a compressed blob, an encrypted payload). See [UseCodec]. `P` must
 *     extend `Payload` (a self-contained, consumer-owned value) — unless
 *     `C` implements `com.ditchoom.buffer.codec.ViewCodec`, the explicit
 *     opt-in for **zero-copy borrowed views** (then `P` may be any type,
 *     including `ReadBuffer`; the view's lifetime is tied to the source
 *     buffer per the `ViewCodec` contract).
 *
 * For protocols that genuinely need a typed list of single bytes the
 * scalar-list shape (`List<UByte>` / `List<Byte>`) is also accepted, but
 * the typed-payload pattern above is the preferred way to model a binary
 * blob.
 *
 * ## Bounding the body
 *
 * The decoder reads against `buffer.limit()`. Callers (or an outer
 * codec) are responsible for narrowing `buffer.limit()` to the body's
 * extent before invoking decode — typical for protocols whose framing
 * carries the body byte count outside the codec's view (MQTT's
 * fixed-header remaining-length variable-byte-integer, parsed by an
 * outer dispatcher; HTTP/2 payload length, parsed by the frame
 * header).
 *
 * ## Simplest case (terminal)
 *
 * ```kotlin
 * @ProtocolMessage
 * data class LogEntry(
 *     val level: UByte,
 *     @RemainingBytes val message: String,  // reads everything after level byte
 * )
 * ```
 *
 * ## Trailing FixedSize fields
 *
 * `@RemainingBytes` may appear before the last constructor parameter,
 * provided every trailing field is fixed-size on the wire (a plain
 * scalar or a value-class scalar). The decoder subtracts the trailers'
 * summed wire bytes from `buffer.limit()` before the body read so the
 * trailers survive intact:
 *
 * ```kotlin
 * @ProtocolMessage
 * data class TextWithChecksum(
 *     val tag: UByte,
 *     @RemainingBytes val text: String,   // bounded to limit() - 4 (the crc)
 *     val crc: UInt,                       // 4-byte FixedSize trailer
 * )
 * ```
 *
 * Variable-size trailers (`@LengthPrefixed`, `@LengthFrom`, another
 * `@RemainingBytes`, `@When`, `@UseCodec`) are rejected by the
 * validator with a focused error: the body decode would have no way
 * to know its end without re-encoding. Move `@RemainingBytes` to the
 * end of the constructor parameter list, or remove the trailer.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class RemainingBytes

/**
 * Marks a field whose byte length is determined by a numeric sibling
 * elsewhere in the message — the length is carried as a separate
 * constructor parameter because the consumer cares about it as a number
 * (flow control, routing) or because the on-wire prefix shape is one
 * `@LengthPrefixed` cannot express (e.g. TLS uint24).
 *
 * Accepted on:
 *   - `String` fields — body is a single UTF-8 string sized by the sibling.
 *   - A `@JvmInline value class` over a single `String` — wire-identical to
 *     the `String` case. See the "Value class over String" section on
 *     [LengthPrefixed].
 *   - `List<T>` where `T` is a `@ProtocolMessage` data class — body is a
 *     sequence of nested-message bodies, byte-bounded by the sibling.
 *   - `T` where `T` is a `@ProtocolMessage` data class or sealed parent —
 *     body is a single nested message; the sibling-derived length covers
 *     the whole nested wire form. Decode narrows `buffer.limit()` to the
 *     bounded extent and delegates to `<TCodec>.decode`; encode delegates
 *     to `<TCodec>.encode` and the user is responsible for sizing the
 *     sibling to the body's wire byte count.
 *
 * ## When to prefer @LengthPrefixed
 *
 * **For adjacent length carriers, prefer `@LengthPrefixed`** when the
 * prefix shape matches one of [LengthPrefix.Byte] / [LengthPrefix.Short] /
 * [LengthPrefix.Int]. A field whose only purpose is to bound the
 * immediately following sibling is a redundant length carrier — modeling
 * it as an independent constructor parameter encodes the same quantity
 * twice (prefix vs. value's `wireSize`). The validator rejects the redundant
 * shape for `String` and `List<T>` bodies.
 *
 * ## When @LengthFrom is the only option
 *
 * Adjacent siblings remain valid for nested `@ProtocolMessage` bodies
 * because `@LengthPrefixed` only supports 1 / 2 / 4-byte prefixes —
 * protocols with non-standard prefix widths cannot express their wire
 * shape via `@LengthPrefixed`. Example: TLS 1.3 handshake header (RFC
 * 8446 §4) uses a 3-byte big-endian length:
 *
 * ```kotlin
 * @ProtocolMessage(wireOrder = Endianness.Big)
 * data class TlsHandshake(
 *     val msgType: UByte,
 *     @WireBytes(3) val length: UInt,                // uint24
 *     @LengthFrom("length") val body: TlsHandshakeBody,
 * )
 * ```
 *
 * Genuine remote-prefix: length carried in a non-adjacent field, often
 * parsed by a different codec or sitting several positions away
 * (MQTT-style header-bounded payloads, parent-passed bounds via
 * `@DispatchOn`, etc.):
 *
 * ```kotlin
 * @ProtocolMessage
 * data class RemoteHeader(
 *     val payloadLength: UShort,     // consumer-visible — flow control, routing
 *     val flags: UByte,
 *     val correlationId: UInt,
 *     @LengthFrom("payloadLength") val payload: String,
 * )
 * ```
 *
 * ## Bound field types
 *
 * `String` (or a value class over `String`), `List<T>` where `T` is a
 * `@ProtocolMessage` data class, a nested `@ProtocolMessage` data class or
 * sealed parent, or a **deferred payload** — either
 * `@UseCodec(C::class) val: P` where `P : Payload`, or the enclosing
 * message's `<P : Payload>` type parameter, decoded by the
 * constructor-injected codec. See [UseCodec] for the payload forms.
 *
 * The payload form is the framable alternative to [RemainingBytes]: both hand
 * a bounded region to a codec the generated code does not own, but
 * `@LengthFrom` takes the bound from the wire instead of from the caller's
 * buffer limit. Three consequences: `frameSize` can size the frame, the
 * payload need not be the last field, and the fields that follow it may be any
 * width (a to-limit payload's trailers must all be fixed-size, since its end is
 * `limit - <trailer bytes>`).
 *
 * The `partial(...)` / `complete(codec)` deferral is generated for this shape
 * too, so a header can be decoded and routed on before a payload codec is
 * chosen.
 *
 * @param field The name of the sibling field that holds the byte length.
 *   Must exist, come before this field, and resolve to either a
 *   non-nullable numeric scalar (`Byte`/`Short`/`Int`/`Long`/`UByte`/
 *   `UShort`/`UInt`/`ULong`) for the simple form `"siblingName"`, or a
 *   value class with a `val` property returning non-nullable `Int` for
 *   the dotted form `"siblingName.property"`.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class LengthFrom(
    val field: String,
)

/**
 * Marks an element-count-prefixed list field: a self-delimiting count of
 * `N` elements (encoded as an unsigned LEB128 variable-length integer via
 * the shipped `UnsignedVarIntCodec`), followed by exactly `N` encoded
 * elements. Each element is self-delimiting through its own codec, so the
 * decoder reads the count and then loops exactly `N` times — no byte-length
 * bound is required.
 *
 * This is the element-count complement to the byte-length list framings
 * ([LengthPrefixed], [LengthFrom], [RemainingBytes]), which all bound a
 * list by a *byte span* and drain to a buffer limit. `@Count` instead
 * carries the element *count*, so the field is self-delimiting and need
 * not be the terminal constructor parameter.
 *
 * Accepted on `List<T>` where `T` is a `@ProtocolMessage` data class or
 * sealed parent (the same element-type universe as `@RemainingBytes
 * val: List<T>` / `@LengthFrom val: List<T>`). The element codec resolves
 * by-name to `${T.simpleName}Codec` in `T`'s package.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class Point(val x: Short, val y: Short)
 *
 * @ProtocolMessage
 * data class Path(
 *     val id: UInt,
 *     @Count val points: List<Point>,   // varint(points.size) then each Point
 * )
 * ```
 *
 * Wire layout:
 * ```text
 *   +---------------------+----------------------------+
 *   | varint(N)           | element_0 element_1 …      |
 *   +---------------------+----------------------------+
 * ```
 *
 * **Mutually exclusive** with [LengthPrefixed], [LengthFrom], and
 * [RemainingBytes] on the same parameter — those are the alternative
 * byte-length list framings. Combining `@Count` with any of them is a
 * compile error.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class Count

/**
 * Overrides the wire width of a numeric field. The [value] specifies the number
 * of bytes on the wire (1-8). Must not exceed the Kotlin type's natural size.
 * Cannot be used on `Float`, `Double`, or `Boolean`.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class CompactHeader(
 *     @WireBytes(3) val length: Int,    // 3 bytes on the wire, decoded into Int
 *     @WireBytes(6) val offset: Long,   // 6 bytes on the wire, decoded into Long
 * )
 * ```
 *
 * @param value Number of bytes on the wire (1-8).
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class WireBytes(
    val value: Int,
)

/**
 * Wire byte order for [ProtocolMessage.wireOrder] and [WireOrder].
 */
enum class Endianness {
    /** Use the buffer's byte order (default — no swap). */
    Default,

    /** Big-endian (network byte order). */
    Big,

    /** Little-endian. */
    Little,
}

/**
 * Overrides the byte order for a single field, taking precedence over
 * [ProtocolMessage.wireOrder]. Use when a protocol mixes byte orders
 * within a single message (e.g., big-endian magic + little-endian lengths).
 *
 * ```kotlin
 * @ProtocolMessage(wireOrder = Endianness.Little)
 * data class MixedHeader(
 *     @WireOrder(Endianness.Big) val magic: UInt,  // overrides to big-endian
 *     val length: UInt,                              // inherits little-endian
 * )
 * ```
 *
 * @param order The byte order for this field on the wire.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class WireOrder(
    val order: Endianness,
)

/**
 * Conditional field: only present on the wire when the [predicate] holds.
 * The field must be nullable. Setting `= null` as the constructor default is conventional
 * (so the data class can be constructed without naming the field when the predicate
 * is false) but is **not** enforced — KSP cannot inspect default expression trees, so
 * any rule the validator can't actually check is not part of the contract.
 *
 * ## Grammar
 *
 * The predicate language is **deliberately narrow**: the validator parses literal
 * forms only — no `&&` / `||`, no `!=`, no field-to-field comparisons, no method calls.
 * If a use case doesn't fit, model it with `@UseCodec` and a custom codec instead.
 * Two forms are accepted:
 *
 * ### 1. Dotted Boolean path on a prior sibling
 *
 * `"<siblingField>"` resolves to a sibling `Boolean` constructor parameter declared
 * before the bound parameter; `"<siblingField>.<property>"` resolves to a `Boolean`-
 * returning `val` on a sibling `@JvmInline value class`.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class OptionalPayload(
 *     val hasExtra: Boolean,
 *     @When("hasExtra") val extra: Int? = null,
 * )
 *
 * @When("flags.willFlag") val willTopic: String? = null
 * ```
 *
 * ### 2. `remaining <op> <int-literal>` *(reserved — not yet implemented)*
 *
 * `"remaining <op> <int>"` where `<op> ∈ {>=, >, ==}` gates the slot on the bounded
 * decode buffer's `remaining()`. The identifier `remaining` is reserved/magic and
 * does not refer to a sibling field. Reserved for a future release; until then,
 * this grammar is documented but not parsed — using it today produces the
 * standard "sibling not found" diagnostic.
 *
 * ## Compound conditions: use a value-class getter
 *
 * The grammar is intentionally minimal — no `&&` / `||` / cross-field comparisons.
 * For predicates that combine multiple flags, model the combined condition as a
 * `val` property on a sibling `@JvmInline value class` and reference it through
 * grammar 1's dotted form. The property is plain Kotlin: any expression that
 * returns `Boolean` is fair game (bit tests on the inner scalar, comparisons
 * against constants, two-flag conjunctions, …).
 *
 * Example — a `keyId` field present only when a frame is both encrypted and
 * carries a header extension:
 *
 * ```kotlin
 * @JvmInline
 * @ProtocolMessage
 * value class FrameFlags(val raw: UByte) {
 *     val encrypted: Boolean get() = (raw.toInt() and 0x01) != 0
 *     val hasHeaderExtension: Boolean get() = (raw.toInt() and 0x02) != 0
 *     // Compound predicate composed in Kotlin, exposed as a single Boolean val:
 *     val carriesKeyId: Boolean get() = encrypted && hasHeaderExtension
 * }
 *
 * @ProtocolMessage
 * data class SecureFrame(
 *     val flags: FrameFlags,
 *     @When("flags.carriesKeyId") val keyId: UInt? = null,
 *     // … rest of the frame
 * )
 * ```
 *
 * The validator only sees `flags.carriesKeyId` returning `Boolean` — the
 * combined logic stays in code where it's testable and refactorable, and the
 * predicate language stays narrow enough to keep the validator's diagnostics
 * actionable.
 *
 * ## Semantics
 *
 * Encoder semantics: when the predicate is `false`, the entire slot is skipped
 * on the wire (zero bytes written, including any `@LengthPrefixed` prefix).
 * When the predicate is `true` and the field's value is `null`, encode throws
 * `EncodeException` with field-path attribution.
 *
 * ## On a lent schema property (`@Packet`, `com.ditchoom.buffer.codec.wire`)
 *
 * Grammar 1's dotted form only: `"field.property"`, where `field` is an earlier `@WireBytes` scalar
 * or `@FlagBits` field and `property` a `Boolean` `val` of its type. The gated field is a `@Lent`
 * length-prefixed text or bytes field whose type owns its absence (its wire contract has `Absent`,
 * `fromWire` and `fold`, as a text or binary `@Tag` value does), or a `@TagBlock` (absent reads as
 * its empty block). The head reads presence from the flags it already holds; encode refuses a value
 * whose presence disagrees with the predicate (`EncodeFailures.conditionMismatch`). Any other
 * placement is a compile error.
 *
 * @param predicate Grammar 1 (`"siblingField"` or `"siblingField.property"`) today;
 *   grammar 2 (`"remaining <op> <int>"`) reserved for a future release.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class When(
    val predicate: String,
)

/**
 * Delegates field decoding/encoding to an existing [Codec][com.ditchoom.buffer.codec.Codec]
 * object.
 *
 * **Use this only for custom, hand-written codecs** — variable-byte-integer encoders,
 * image-bitmap parsers, var-byte-int reason-code encodings, and the like. If the field's
 * type is itself annotated with [ProtocolMessage], declare the field with that type
 * directly instead — the processor generates the codec by convention and wires it up
 * automatically, including sealed dispatch and forward references to codecs generated
 * in the same compilation round. `@UseCodec` cannot forward-reference a KSP-generated
 * codec class.
 *
 * The referenced [codec] must be a Kotlin `object` implementing `Codec<T>` (or, for
 * the bounding shape, [BoundingLengthCodec][com.ditchoom.buffer.codec.BoundingLengthCodec]).
 * Standalone `expect`/`actual` codecs are supported (Kotlin linker resolves the
 * platform-side actual at the call site).
 *
 * ## Bare scalar — codec reads directly from the buffer
 *
 * ```kotlin
 * @ProtocolMessage
 * data class Message(
 *     @UseCodec(VariableIntCodec::class) val length: Int,
 * )
 * // Generated: val length = VariableIntCodec.decode(buffer, context)
 * ```
 *
 * ## Length-prefixed payload — typed binary slot framed by an inline prefix
 *
 * ```kotlin
 * @ProtocolMessage
 * data class V5Properties(
 *     @LengthPrefixed @UseCodec(JpegBitmapCodec::class) val bitmap: ImageBitmap,
 * )
 * // Generated: read 2-byte UShort prefix, narrow buffer.limit() by the prefix value,
 * // run JpegBitmapCodec.decode(buffer, context), restore the outer limit on finally.
 * ```
 *
 * ## Length-prefixed list — codec is `BoundingLengthCodec<UInt>` driving a var-width prefix
 *
 * ```kotlin
 * @ProtocolMessage
 * data class V5Connect(
 *     @LengthPrefixed @UseCodec(MqttRemainingLengthCodec::class) val properties: List<V5Property>,
 * )
 * // Generated: prefix codec writes a variable-byte-integer header carrying the
 * // body byte count; element loop runs against the bounded region.
 * ```
 *
 * ## Bounded by a sibling — `@LengthFrom` provides the byte count
 *
 * ```kotlin
 * @ProtocolMessage
 * data class ImageFrame(
 *     val bitmapLength: UShort,
 *     @UseCodec(PngBitmapCodec::class) @LengthFrom("bitmapLength") val bitmap: ImageBitmap,
 * )
 * // ImageBitmap : Payload; PngBitmapCodec is an object implementing Codec<ImageBitmap>.
 * // Generated: narrow buffer.limit() to bitmapLength bytes, call PngBitmapCodec.decode,
 * // restore the outer limit on finally.
 * ```
 *
 * Unlike [RemainingBytes], the byte count is on the wire, so this shape stays
 * framable: `frameSize` walks the sibling and reports the total without
 * running your codec. The codec **must consume its whole region** — stopping
 * short desynchronises every field after it, so decode throws
 * [com.ditchoom.buffer.codec.DecodeException] rather than continuing at the
 * wrong offset.
 *
 * ## Extension pattern — ship your own per-charset / per-format codec
 *
 * The library ships exactly one built-in string codec
 * ([com.ditchoom.buffer.codec.AsciiStringCodec], 7-bit ASCII). Other charsets
 * (Latin-1, UTF-16 BE/LE, Modified UTF-8) and binary formats (PNG, MQTT
 * remaining-length, etc.) live in consumer code: each one carries
 * charset-specific nuance (BOM policy, surrogate handling, JVM-class-file
 * quirks for Modified UTF-8) the consumer can resolve better than the
 * framework. Author a Kotlin `object` implementing `Codec<T>` and plug it in
 * via `@UseCodec` — the `AsciiStringCodec` source is the canonical template:
 *
 * ```kotlin
 * // readText / writeText with a charset: com.ditchoom.buffer.text (artifact buffer-text)
 * object Latin1StringCodec : Codec<String> {
 *     override fun decode(buffer: ReadBuffer, context: DecodeContext): String =
 *         buffer.readText(buffer.remaining(), Charset.ISOLatin1)
 *     override fun encode(buffer: WriteBuffer, value: String, context: EncodeContext) {
 *         buffer.writeText(value, Charset.ISOLatin1)
 *     }
 *     override fun wireSize(value: String, context: EncodeContext): WireSize = WireSize.exact(value.length)
 * }
 * ```
 *
 * ## On a type, or on an interface
 *
 * `@UseCodec(AlertCodec::class)` on a class names that class's codec. Every field of that type
 * in a `@ProtocolMessage` then uses it, with no annotation on the field. The closest wins: a
 * field's own `@UseCodec`, then the one on its type. The codec must be an `object` implementing
 * `Codec<ThatClass>`; anything else is a build error at the class. A class is either
 * `@ProtocolMessage` (generated codec) or `@UseCodec` (your codec), never both.
 *
 * On an interface it may be repeated, once per type the codec handles (the `T` of its
 * `Codec<T>`), as the interface's default for those types. buffer-codec only checks it
 * (an object, a `Codec<T>`, one codec per `T`); layers that generate APIs from the interface
 * read it. A repeat on a class or a parameter is an error.
 *
 * ## When NOT to use @UseCodec
 *
 * For nested `@ProtocolMessage` types, attach length annotations directly to the field
 * — `@UseCodec` is unnecessary and forward-reference-incompatible:
 *
 * ```kotlin
 * @ProtocolMessage
 * data class Body(@LengthPrefixed val name: String)
 *
 * @ProtocolMessage
 * data class Frame(
 *     val length: UShort,
 *     @LengthFrom("length") val body: Body,  // Body has @ProtocolMessage — no @UseCodec
 * )
 * ```
 *
 * Composes with [LengthPrefixed], [RemainingBytes], and [LengthFrom].
 *
 * @param codec A `KClass` referencing a Kotlin `object` that implements `Codec<T>`
 *   (or `BoundingLengthCodec<UInt>` when paired with `@LengthPrefixed` on a `List<T>`).
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
@Repeatable
annotation class UseCodec(
    val codec: kotlin.reflect.KClass<*>,
)

/**
 * Marks a `@ProtocolMessage` class (typically a sealed parent) with a framing
 * length prefix that is computed from — and bounds — the body's wire size.
 *
 * The framework owns framing: the encode path emits the prefix carrying the
 * encoded body's byte count, the decode path reads the prefix, narrows
 * `buffer.limit()` to bound the body, and asserts strict consumption.
 * `@FramedBy` is structural and handles both fixed-size and variable-size
 * bodies uniformly.
 *
 * Sealed-parent composition: when applied to a `@ProtocolMessage` sealed
 * parent, every variant inherits the framing rule. There is no per-variant
 * override — protocols whose framing varies by variant are out of scope for
 * this annotation. Validator enforces that every variant of a `@FramedBy`
 * parent has the named [after] field as a FixedSize discriminator.
 *
 * @param codec A `KClass` referencing a Kotlin `object` that implements
 *   `BoundingLengthCodec<UInt>`. The codec drives prefix wire format
 *   (var-byte-int, fixed-width, etc.) and provides `maxWireSize` so the
 *   emitter can size the slack region for the slicing scheme.
 * @param after Names a sibling constructor field that the prefix sits
 *   immediately *after* on the wire. Empty (default) means the prefix is at
 *   offset 0. The named field must exist and — when the class carries
 *   `@PacketType` — be the discriminator. It must either have Exact wire
 *   width (fixed-width scalars / value classes wrapping them) or be a
 *   **varint value class** (inner scalar carrying
 *   `@UseCodec(<VariableLengthCodec>)`, e.g. an HTTP/3 frame type): the
 *   emit then measures the header's width per value via the codec instead
 *   of a compile-time constant.
 *
 * ```kotlin
 * @ProtocolMessage
 * @FramedBy(MqttRemainingLengthCodec::class, after = "header")
 * sealed interface MqttPacket {
 *     // Each variant declares its own header field; the framework writes
 *     // the prefix between header and body, computed from body bytes.
 * }
 * ```
 */
@Target(AnnotationTarget.CLASS)
// SOURCE, not BINARY: `@FramedBy` is a pure compile-time codegen directive, read
// by KSP only off the same-round *source* symbol it annotates (or its same-module
// sealed parent — Kotlin pins sealed subclasses to the parent's module). A field
// whose type is a `@FramedBy` message in another module delegates to that type's
// generated by-name codec instead of re-reading the annotation, so SOURCE leaves
// codegen unchanged while dropping the annotation — and its `codec = ...::class`
// arg — from the `.class` file and Kotlin's `@Metadata`. This keeps a *nested*
// codec KClass (`codec = Outer.Inner::class`) out of the metadata that
// proguard-core 9.3.2 cannot resolve. Contrast with `@UseCodec` / `@ProtocolMessage`
// / `@EnumDefault`, which are read off *dependency-module* types and must stay BINARY.
@Retention(AnnotationRetention.SOURCE)
annotation class FramedBy(
    val codec: kotlin.reflect.KClass<out com.ditchoom.buffer.codec.BoundingLengthCodec<UInt>>,
    val after: String = "",
)

/**
 * Specifies a custom discriminator type for a `@ProtocolMessage` sealed interface.
 *
 * By default, `@PacketType` dispatch reads a single byte and matches its full value.
 * `@DispatchOn` overrides this: the processor reads the specified [type] first, then
 * dispatches on the property marked `@DispatchValue` within that type.
 *
 * This enables protocols with bit-packed headers where the discriminator is not
 * the full byte. The discriminator value is forwarded to sub-codecs via `CodecContext`,
 * so variants can access fields like flags without re-reading.
 *
 * ```kotlin
 * @JvmInline
 * @ProtocolMessage
 * value class MqttFixedHeader(val raw: UByte) {
 *     @DispatchValue
 *     val packetType: Int get() = raw.toUInt().shr(4).toInt()
 *     val flags: UByte get() = (raw.toUInt() and 0x0Fu).toUByte()
 * }
 *
 * @DispatchOn(MqttFixedHeader::class)
 * sealed interface MqttControlPacket {
 *     @PacketType(1) @ProtocolMessage data class Connect(...) : MqttControlPacket
 *     @PacketType(3) @ProtocolMessage data class Publish(val header: MqttFixedHeader, ...) : MqttControlPacket
 *     @PacketType(12) object PingRequest : MqttControlPacket
 * }
 * ```
 *
 * @param type A `KClass` referencing a `@ProtocolMessage` type (typically a value class)
 *   that contains a `@DispatchValue`-annotated property.
 */
@Target(AnnotationTarget.CLASS)
// SOURCE, not BINARY: `@DispatchOn` is a pure compile-time codegen directive, read
// by KSP only off the same-round *source* sealed parent it annotates (or that
// parent reached through a same-module sealed supertype). A field whose type is a
// `@DispatchOn` message in another module delegates to that type's generated
// by-name codec instead of re-reading the annotation, so SOURCE leaves codegen
// unchanged while dropping the annotation — and its `type = ...::class` arg —
// from the `.class` file and Kotlin's `@Metadata`. This keeps a *nested*
// discriminator KClass (`type = Outer.Inner::class`) out of the metadata that
// proguard-core 9.3.2 cannot resolve. NB: `@DispatchValue` (read off the resolved,
// possibly cross-module discriminator type) must stay BINARY — see below.
@Retention(AnnotationRetention.SOURCE)
annotation class DispatchOn(
    val type: kotlin.reflect.KClass<*>,
)

/**
 * Marks a property as the dispatch value within a `@DispatchOn` discriminator type.
 *
 * The annotated property must return an `Int`. The generated dispatch codec reads the
 * discriminator type, evaluates this property, and uses the result to match against
 * `@PacketType` values.
 *
 * Exactly one property per class may be annotated with `@DispatchValue`.
 *
 * ```kotlin
 * @JvmInline
 * @ProtocolMessage
 * value class MqttFixedHeader(val raw: UByte) {
 *     @DispatchValue
 *     val packetType: Int get() = raw.toUInt().shr(4).toInt()
 *
 *     val flags: UByte get() = (raw.toUInt() and 0x0Fu).toUByte()
 * }
 * ```
 *
 * @see DispatchOn
 */
@Target(AnnotationTarget.PROPERTY)
// BINARY (not SOURCE, unlike `@DispatchOn`): this is read off the *resolved*
// `@DispatchOn(type = ...)` discriminator type's property, which can live in a
// dependency module, so it must survive to that type's bytecode for a downstream
// module's KSP round to see it. It carries no `KClass` arg, so BINARY costs no
// proguard-core exposure.
@Retention(AnnotationRetention.BINARY)
annotation class DispatchValue

/**
 * Marks a `@ProtocolMessage` sealed dispatch parent as **forward compatible**:
 * a decoder that hits a discriminator it does not recognize **skips** the
 * unknown variant's framed payload and **preserves** it verbatim into the
 * [unknown] variant, instead of throwing `DecodeException`.
 *
 * This lets newer protocol ops survive a round-trip through an older decoder
 * (relay) or an on-disk frame (persistence): the bytes are read into an opaque
 * buffer on decode and re-emitted byte-for-byte on encode.
 *
 * ## Requirements (enforced at compile time)
 *
 * 1. The annotated type must also carry [FramedBy] — you cannot skip a variant
 *    whose length you cannot measure. The framing prefix bounds the payload the
 *    decoder skips.
 * 2. The annotated type must use [DispatchOn] dispatch with either a
 *    **single-byte** discriminator (the preserved opcode is one byte,
 *    re-encoded verbatim) or a **varint** discriminator — a value class whose
 *    inner scalar is `@UseCodec(<VariableLengthCodec>) raw: Long | ULong`
 *    (QUIC varint, LEB128, …). A varint opcode is preserved as its full
 *    decoded value and re-encoded through the discriminator's own codec, so a
 *    multi-byte GREASE-style type round-trips in its canonical minimal
 *    encoding. Fixed multi-byte discriminators (UShort/UInt) are not
 *    supported.
 * 3. [unknown] must name a member of the sealed type marked [UnknownVariant],
 *    whose primary constructor is shaped `(opcode: Int, raw: PlatformBuffer)`
 *    (a `ReadBuffer`-typed `raw` is also accepted). For a single-byte
 *    discriminator `opcode` is `Int` and carries the discriminator byte; for
 *    a varint discriminator it must be the discriminator's own inner type
 *    (`Long` / `ULong`) and carries the full decoded type value. `raw`
 *    carries the opaque framed payload, excluding the opcode and length
 *    prefix.
 *
 * ```kotlin
 * @ProtocolMessage
 * @DispatchOn(OpCode::class)
 * @FramedBy(OpLengthCodec::class, after = "header")
 * @ForwardCompatible(unknown = Op.Unknown::class)
 * sealed interface Op {
 *     @ProtocolMessage @PacketType(value = 0x12, wire = 0x12)
 *     data class Scroll(val header: OpCode, /* ... */) : Op
 *
 *     @UnknownVariant
 *     data class Unknown(val opcode: Int, val raw: PlatformBuffer) : Op
 * }
 * ```
 *
 * Preserved bytes are allocated through [ForwardCompatibleFactoryKey] (default
 * `BufferFactory.managed()` — GC lifetime, no manual free). A caller wanting
 * native/pooled memory injects a pool-backed factory via that context key and
 * owns freeing.
 *
 * @param unknown The [UnknownVariant]-marked member of the sealed type that
 *   receives skipped-and-preserved ops.
 * @see UnknownVariant
 * @see ForwardCompatibleFactoryKey
 */
@Target(AnnotationTarget.CLASS)
// SOURCE, not BINARY: `@ForwardCompatible` is a pure compile-time codegen
// directive, read by KSP only on the same-round *source* sealed parent it
// annotates (discovery is driven by `@ProtocolMessage`, which stays BINARY).
// SOURCE annotations remain visible on source symbols, so codegen is
// unaffected — while dropping the annotation from both the `.class` file and
// Kotlin's `@Metadata` keeps its nested-`KClass` arg (`unknown = ...::class`)
// out of the metadata that proguard-core 9.3.2 cannot resolve. Contrast with
// `@ProtocolMessage` / `@EnumDefault`, which are read off *dependency-module*
// types and must stay BINARY.
@Retention(AnnotationRetention.SOURCE)
annotation class ForwardCompatible(
    val unknown: kotlin.reflect.KClass<*>,
)

/**
 * Marks the single sealed-variant sink that a [ForwardCompatible] union skips
 * unknown discriminators into. The marked variant must **not** carry
 * [PacketType] — it is the `else` arm of dispatch, never matched by value — and
 * its primary constructor must be `(opcode: Int, raw: PlatformBuffer)` (a
 * `ReadBuffer`-typed `raw` is also accepted). For a *varint* discriminator the
 * opcode parameter is instead the discriminator's own inner type (`Long` /
 * `ULong`), carrying the full decoded type value — see [ForwardCompatible]
 * requirement 3.
 *
 * @see ForwardCompatible
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class UnknownVariant

/**
 * Marks the single enum entry a generated enum-field codec falls back to when it decodes an
 * ordinal it doesn't recognize — a forward-compatibility sink, the enum analogue of
 * [ForwardCompatible]/[UnknownVariant] for sealed unions.
 *
 * An enum `@ProtocolMessage` field rides on the wire as its `ordinal`, encoded with the
 * self-delimiting unsigned-LEB128 `UnsignedVarIntCodec`. Because the discriminator is a varint, an
 * **older** decoder always reads the right number of bytes for a **newer** entry's ordinal — the
 * framing never breaks; it just sees an ordinal past its known range. With this annotation, that
 * decode resolves to the marked entry (`entries.getOrElse(ord) { <default> }`); without it, an
 * out-of-range ordinal throws [DecodeException].
 *
 * Exactly one entry per enum may carry it (a second is a compile error). Enums are append-only on
 * the wire (ordinal is wire-significant) — add entries at the end, never reorder.
 *
 * ```kotlin
 * @ProtocolMessage
 * enum class Intensity { @EnumDefault Normal, Bold, Faint }
 * ```
 */
@Target(AnnotationTarget.FIELD, AnnotationTarget.PROPERTY)
@Retention(AnnotationRetention.BINARY)
annotation class EnumDefault

/**
 * Pins the text policy for a `String` field (or a value class over `String`), or sets the
 * message-level default when applied to a `@ProtocolMessage` class. One declaration governs
 * BOTH directions — the generated encode and decode use the same policy, so a field's
 * strictness cannot drift between them.
 *
 * Resolution precedence, fixed at compile time: field `@UseTextPolicy` → message
 * `@UseTextPolicy` → `Utf8.Strict`.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class Publish(
 *     @UseTextPolicy(Utf8.Strict::class)     // malformed topic fails the encode, atomically
 *     @LengthPrefixed val topic: String,
 *     @UseTextPolicy(Utf8.Lenient::class)    // telemetry text: always encodes (U+FFFD)
 *     @LengthPrefixed val debugNote: String,
 *     @LengthPrefixed val payload: String,   // unpinned → context key → Utf8.Strict
 * )
 * ```
 *
 * @param policy A `KClass` referencing [com.ditchoom.buffer.Utf8.Lenient],
 *   [com.ditchoom.buffer.Utf8.Strict], or a Kotlin `object` implementing
 *   `TextPolicyProvider` (for `TextPolicy.custom` compositions — annotations cannot hold
 *   instances). `Utf8.Checked` is rejected at compile time: generated linear codec bodies
 *   have no channel for a checked result.
 */
@Target(AnnotationTarget.VALUE_PARAMETER, AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class UseTextPolicy(
    val policy: kotlin.reflect.KClass<*>,
)

/**
 * Packs several small values into one `Int` or `Long`, with no object per value and no shifts
 * written by you. You write the class and the property types; the build writes the packing, a
 * factory function and the codec.
 *
 * ```kotlin
 * @Packed
 * @JvmInline
 * value class Reading internal constructor(val bits: Long) {
 *     val celsius: Float get() = unpackCelsius()
 *     val seconds: Short get() = unpackSeconds()
 *     val sensor: Short get() = unpackSensor()
 * }
 *
 * val r = Reading(celsius = 21.5f, seconds = 90, sensor = 3)   // generated factory
 * ReadingCodec.encode(buffer, r, EncodeContext.Empty)          // generated codec
 * ```
 *
 * ## What is generated
 * - `internal fun Reading.unpackCelsius(): Float` (one per part), which your getters call.
 * - `fun Reading(celsius: Float, seconds: Short, sensor: Short): Reading`, with the class's visibility.
 * - `object ReadingCodec : Codec<Reading>`.
 *
 * ## Rules
 * - The storage is the one constructor property: `Int`, `UInt`, `Long` or `ULong`. The constructor
 *   is `internal`, so the factory is the way in.
 * - **The parts are the public properties declared in the class body, in declaration order.** Each
 *   needs an explicit type and a getter written `get() = unpackName()` on one line. A computed
 *   property cannot live in this class; write it as an extension function.
 * - A part is a `Boolean`, `Byte`, `UByte` (1 byte), `Short`, `UShort` (2), `Int`, `UInt`, `Float` (4),
 *   or a value class over one of these. `Long`, `ULong` and `Double` need 8 bytes and so cannot share
 *   a value; an enum has no fixed width. At least two parts.
 * - The parts need at most the storage's bytes. Fewer is fine: the spare high bits are zero.
 * - **The wire bytes are those of a `data class` with the same fields in the same order**, byte order
 *   annotations included ([wireOrder] for the class, [WireOrder] on a property). The first part is
 *   in the highest used bits.
 *
 * ## The order is the wire format
 * Moving, adding or removing a property changes the bytes, and nothing fails to compile. Pin the layout
 * with a test that holds the expected bytes of one value:
 * ```kotlin
 * assertContentEquals(byteArrayOf(0x3F, 0x80.toByte()), encodeToBytes(Flags.of(a = true, b = 5)))
 * ```
 * The generated source is also a guard: commit it as a golden file (this repo does, under
 * `codec-snapshots`), so a reordered property shows up as a diff in review.
 *
 * ## Equality
 * Two values are equal when their `bits` are. Parts always unpack from the used bits, so a value
 * made by the factory or the codec has zero spare bits. The internal constructor can be handed any
 * number: two such values with different spare bits are not equal although every part is.
 *
 * Cost: building, reading a part, encoding and decoding allocate nothing.
 *
 * @param wireOrder The byte order for every part, unless a property carries its own [WireOrder].
 */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.BINARY)
annotation class Packed(
    val wireOrder: Endianness = Endianness.Default,
)

/**
 * Marks a constructor parameter whose value does not come from the bytes: the caller of `decode` hands
 * it in. The codec never writes it and never reads it. buffer-codec knows nothing about where such a
 * value comes from (a topic, a request path, a connection id); that is the caller's business.
 *
 * ```kotlin
 * @ProtocolMessage
 * data class Sample(@FromOutside val sensor: SensorId, val celsius: Float)
 *
 * val sample = SampleCodec.decode(buffer, context, sensor = SensorId(7))   // sensor is required: no default
 * SampleCodec.encode(buffer, sample, context)                              // writes only celsius
 * ```
 *
 * ## What is generated
 * The codec is an `Encoder<Sample>`, not a `Codec<Sample>`: its `decode` has one extra parameter per
 * outside value, named after the property, so a missing value does not compile. A value class passes
 * as its primitive: building and decoding allocate nothing for it.
 *
 * ## Rules
 * - No default value, no nullable type, no other annotation on the parameter, and not named `buffer`
 *   or `context`.
 * - A message that is a direct field of another message adds its outside values to the outer decode
 *   (same name and type merge into one parameter; the same name with another type is an error).
 * - A message whose codec you bring with `@UseCodec` (on the class, or on a field holding it) cannot
 *   have outside values: your decoder reads the whole message from the bytes. Build error.
 * - Not supported where the codec could not pass the value on: a list element, a length-prefixed or
 *   conditional message, a sealed variant, a type with a payload type parameter. Each is a build error
 *   at that line.
 */
@Target(AnnotationTarget.VALUE_PARAMETER)
@Retention(AnnotationRetention.BINARY)
annotation class FromOutside
