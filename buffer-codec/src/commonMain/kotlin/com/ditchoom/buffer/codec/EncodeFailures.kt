package com.ditchoom.buffer.codec

/*
 * Failures a generated size-first `encodeInto` reports. Each is its own type with its numbers as
 * fields, and the message is built here, so the generated method carries only the `throw`.
 */

/** The part at [fieldPath] wrote [writtenBytes] where its size was computed as [declaredBytes]. */
class EncodedSizeMismatchException(
    fieldPath: String,
    val declaredBytes: Int,
    val writtenBytes: Int,
) : EncodeException(fieldPath, "sized at $declaredBytes bytes but wrote $writtenBytes")

/** The part at [fieldPath] is [byteCount] bytes; its length prefix holds at most [maxBytes]. */
class LengthPrefixOverflowException(
    fieldPath: String,
    val byteCount: Int,
    val maxBytes: Long,
) : EncodeException(fieldPath, "$byteCount bytes exceed the length prefix's maximum of $maxBytes")

/** The field at [fieldPath] is null although its `@When` [condition] holds. */
class WhenFieldMissingException(
    fieldPath: String,
    val condition: String,
) : EncodeException(fieldPath, "@When(\"$condition\") holds but the field is null")
