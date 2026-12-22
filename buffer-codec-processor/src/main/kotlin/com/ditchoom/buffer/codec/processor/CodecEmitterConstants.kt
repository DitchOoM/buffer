package com.ditchoom.buffer.codec.processor

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.U_LONG

/*
 * Shared compile-time constants for [CodecEmitter] — qualified names, KotlinPoet
 * [ClassName]/[MemberName] handles, and the scalar-kind lookup tables. Extracted
 * verbatim from `CodecEmitter`'s companion object as the first step of the
 * incremental file split; these are package-`internal` so the unqualified
 * references throughout `CodecEmitter` resolve unchanged (byte-identical codegen
 * verified by the snapshot suite).
 */

internal const val PROTOCOL_MESSAGE_QNAME = "com.ditchoom.buffer.codec.annotations.ProtocolMessage"
internal const val PAYLOAD_QNAME = "com.ditchoom.buffer.codec.Payload"
internal const val PAYLOAD_PKG = "com.ditchoom.buffer.codec"
internal const val PAYLOAD_SIMPLE = "Payload"
internal const val OWNED_BYTES_HANDLE_QNAME = "com.ditchoom.buffer.codec.OwnedBytesHandle"
internal const val BOUNDING_LENGTH_CODEC_QNAME = "com.ditchoom.buffer.codec.BoundingLengthCodec"
internal const val VARIABLE_LENGTH_CODEC_QNAME = "com.ditchoom.buffer.codec.VariableLengthCodec"
internal const val VIEW_CODEC_QNAME = "com.ditchoom.buffer.codec.ViewCodec"
internal const val FRAMED_BY_QNAME = "com.ditchoom.buffer.codec.annotations.FramedBy"
internal const val FRAME_DETECTOR_QNAME = "com.ditchoom.buffer.codec.FrameDetector"

// Batching gate. A coalesced read targets exactly 2, 4, or 8 bytes —
// the natural-width reads on `ReadBuffer`. 3/5/6/7 prefixes are
// never emitted; the coalescer keeps them as individual reads.
internal val BATCH_ALIGNMENTS = setOf(2, 4, 8)

// A coalesced batch reads at most a single `Long` (8 bytes) at once.
internal const val MAX_BATCH_BYTES = Long.SIZE_BYTES

// Wire widths of the batch accumulator reads, in bytes.
internal const val SHORT_BATCH_BYTES = Short.SIZE_BYTES
internal const val INT_BATCH_BYTES = Int.SIZE_BYTES
internal const val LONG_BATCH_BYTES = Long.SIZE_BYTES

// Corresponding bit widths (`bytes * 8`) used for the shift/or assembly.
internal const val SHORT_BATCH_BITS = Short.SIZE_BITS
internal const val INT_BATCH_BITS = Int.SIZE_BITS
internal const val LONG_BATCH_BITS = Long.SIZE_BITS

// Hex formatting of discriminator/label literals: base-16, zero-padded to two
// digits so a single byte always renders as `0xNN`.
internal const val HEX_RADIX = 16
internal const val HEX_BYTE_PAD = 2

// The `bytes` extension property (`Int.bytes` / `Long.bytes` to ByteCount) by name: KotlinPoet
// has no handle for an extension property, so emitted text spells it and the import is added
// after rendering (see `withBufferExtensionImports`).
internal const val BYTES_PROP = "bytes"

internal val BYTE_ORDER_CN = ClassName("com.ditchoom.buffer", "ByteOrder")
internal val SWAP_BYTES_MN = MemberName("com.ditchoom.buffer", "swapBytes")

internal val SUPPORTED_SCALARS =
    mapOf(
        "kotlin.Boolean" to ScalarKind.Boolean,
        "kotlin.UByte" to ScalarKind.UByte,
        "kotlin.UShort" to ScalarKind.UShort,
        "kotlin.UInt" to ScalarKind.UInt,
        "kotlin.ULong" to ScalarKind.ULong,
        "kotlin.Byte" to ScalarKind.Byte,
        "kotlin.Short" to ScalarKind.Short,
        "kotlin.Int" to ScalarKind.Int,
        "kotlin.Long" to ScalarKind.Long,
        "kotlin.Float" to ScalarKind.Float,
        "kotlin.Double" to ScalarKind.Double,
    )

// Slice — qnames accepted as `@DispatchValue`
// property return types, mapped to the kind that drives the
// dispatch-site Int coercion. Long / ULong are excluded — the
// `@PacketType.value` annotation parameter is `Int` and can't
// address values beyond `Int.MAX_VALUE`. Mirror of the
// ProtocolMessageProcessor `DISPATCH_VALUE_RETURN_RANGES`
// validator-side set.
internal val DISPATCH_VALUE_RETURN_KINDS =
    mapOf(
        "kotlin.Boolean" to ScalarKind.Boolean,
        "kotlin.Byte" to ScalarKind.Byte,
        "kotlin.UByte" to ScalarKind.UByte,
        "kotlin.Short" to ScalarKind.Short,
        "kotlin.UShort" to ScalarKind.UShort,
        "kotlin.Int" to ScalarKind.Int,
        "kotlin.UInt" to ScalarKind.UInt,
    )

internal val READ_BUFFER_CN = ClassName("com.ditchoom.buffer", "ReadBuffer")
internal val WRITE_BUFFER_CN = ClassName("com.ditchoom.buffer", "WriteBuffer")
internal val PLATFORM_BUFFER_CN = ClassName("com.ditchoom.buffer", "PlatformBuffer")
internal val BUFFER_FACTORY_CN = ClassName("com.ditchoom.buffer", "BufferFactory")
internal val BUFFER_FACTORY_DEFAULT_MN =
    MemberName("com.ditchoom.buffer", "Default")
internal val CODEC_CN = ClassName("com.ditchoom.buffer.codec", "Codec")
internal val ENCODER_CN = ClassName("com.ditchoom.buffer.codec", "Encoder")
internal val DECODER_CN = ClassName("com.ditchoom.buffer.codec", "Decoder")
internal val DECODE_CONTEXT_CN = ClassName("com.ditchoom.buffer.codec", "DecodeContext")
internal val ENCODE_CONTEXT_CN = ClassName("com.ditchoom.buffer.codec", "EncodeContext")
internal val WIRE_SIZE_CN = ClassName("com.ditchoom.buffer.codec", "WireSize")
internal val ILLEGAL_ARGUMENT_EXCEPTION_CN = ClassName("kotlin", "IllegalArgumentException")
internal val FRAMED_BODY_TRUNCATED_CN = ClassName("com.ditchoom.buffer.codec", "FramedBodyTruncatedException")
internal val FRAMED_BODY_LENGTH_MISMATCH_CN = ClassName("com.ditchoom.buffer.codec", "FramedBodyLengthMismatchException")
internal val REGION_PAST_LIMIT_CN = ClassName("com.ditchoom.buffer.codec", "RegionPastLimitException")
internal val PEEK_RESULT_CN = ClassName("com.ditchoom.buffer.codec", "FrameSize")
internal val FRAME_SIZE_CN = ClassName("com.ditchoom.buffer.codec", "FrameSize")
internal val WIRE_BYTE_COUNT_CN = ClassName("com.ditchoom.buffer.codec", "WireByteCount")
internal val FRAMING_SIZE_EXCEPTION_CN = ClassName("com.ditchoom.buffer.codec", "FramingSizeException")
internal val FRAME_DETECTOR_CN = ClassName("com.ditchoom.buffer.codec", "FrameDetector")
internal val STREAM_PROCESSOR_CN = ClassName("com.ditchoom.buffer.stream", "StreamProcessor")
internal val DECODE_EXCEPTION_CN = ClassName("com.ditchoom.buffer.codec", "DecodeException")

/**
 * `declaredFrameBytes(header, declared)`: the Long-safe frame total every
 * wire-supplied bounding length goes through before it is added, sliced or
 * allocated with. Rejects a declaration past `Int` range with
 * `FrameTooLargeException` instead of wrapping it.
 */
internal val FRAME_TOO_LARGE_EXCEPTION_CN = ClassName("com.ditchoom.buffer.codec", "FrameTooLargeException")

internal val DECLARED_FRAME_BYTES_MN = MemberName("com.ditchoom.buffer.codec", "declaredFrameBytes")

/**
 * The `declaredFrameBytes` argument for a bounding length local of [type]:
 * `ULong` has its own overload; every other integer kind widens exactly
 * through `toLong()`.
 */
internal fun declaredLengthArg(
    valueExpr: String,
    type: TypeName,
): String = if (type == U_LONG) valueExpr else "$valueExpr.toLong()"

/**
 * A declared length as the `Long` a failure reports it through. A length arrives as an
 * unsigned scalar, a `Long` or an `Int`; only `Int` and `Long` have a `bytes` receiver,
 * so the widening is spelled out unless [declaredLengthArg] already did it.
 */
internal fun lengthArgAsLong(valueExpr: String): String = if (valueExpr.endsWith(".toLong()")) valueExpr else "$valueExpr.toLong()"

internal val ENCODE_EXCEPTION_CN = ClassName("com.ditchoom.buffer.codec", "EncodeException")
internal val FRAMED_ENCODER_CN = ClassName("com.ditchoom.buffer.codec", "FramedEncoder")
internal val LENGTH_PREFIXED_LIST_ENCODER_CN =
    ClassName("com.ditchoom.buffer.codec", "LengthPrefixedListEncoder")
internal val FORWARD_COMPATIBLE_FACTORY_KEY_CN =
    ClassName("com.ditchoom.buffer.codec", "ForwardCompatibleFactoryKey")
internal val BUFFER_FACTORY_MANAGED_MN =
    MemberName("com.ditchoom.buffer", "managed")
internal val BUFFER_BYTES_MN =
    MemberName("com.ditchoom.buffer", "bytes", isExtension = true)

// Accepted types for the `@UnknownVariant` `raw` parameter — the
// opaque preserved payload. `factory.allocate(...)` yields a
// `PlatformBuffer` (assignable to a `ReadBuffer`-typed field too),
// so both are valid declared types.
internal val FORWARD_COMPATIBLE_RAW_QNAMES =
    setOf("com.ditchoom.buffer.PlatformBuffer", "com.ditchoom.buffer.ReadBuffer")

// Accepted types for the `@UnknownVariant` `opcode` parameter. `Int`
// is the legacy single-byte-discriminator shape (carries the
// discriminator byte); `Long` / `ULong` are the varint-discriminator
// shapes (carry the discriminator's full decoded value) — F2/F5
// require them to match the discriminator's inner scalar kind.
internal val FORWARD_COMPATIBLE_OPCODE_QNAMES =
    setOf("kotlin.Int", "kotlin.Long", "kotlin.ULong")
internal val CHARSET_CN = ClassName("com.ditchoom.buffer", "Charset")

internal val STRING_NULLABLE_TN = ClassName("kotlin", "String").copy(nullable = true)

// The shipped unsigned-LEB128 codec a generated enum field rides its ordinal on.
internal val UNSIGNED_VARINT_CODEC_CN = ClassName("com.ditchoom.buffer.codec", "UnsignedVarIntCodec")

// Upper bound on the initial capacity a `@Count` list decode pre-allocates from
// the decoded element count. A hostile varint can request up to 2^31-1 elements;
// pre-sizing to that would let a few header bytes force a huge allocation. The
// list still grows past this cap when a frame legitimately carries more elements
// (the underlying buffer reads fail fast long before that on a truncated frame).
internal const val COUNT_PREFETCH_CAP = 1024

/** The variant decode a `@DispatchOn` dispatcher calls with the header it already read. */
internal const val DECODE_AFTER_HEADER = "decodeAfterHeader"
