package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount

/*
 * Failures a generated size-first `encodeInto` reports. Each is its own type with its numbers as
 * fields, and the message is built here, so the generated method carries only the `throw`.
 */

/** The part at [fieldPath] wrote [writtenBytes] where its size was computed as [declaredBytes]. */
class EncodedSizeMismatchException(
    fieldPath: String,
    val declaredBytes: ByteCount,
    val writtenBytes: ByteCount,
) : EncodeException(fieldPath, "sized at ${declaredBytes.inWholeBytes} bytes but wrote ${writtenBytes.inWholeBytes}")

/** The part at [fieldPath] is [byteCount] bytes; its length prefix holds at most [maxBytes]. */
class LengthPrefixOverflowException(
    fieldPath: String,
    val byteCount: ByteCount,
    val maxBytes: ByteCount,
) : EncodeException(
        fieldPath,
        "${byteCount.inWholeBytes} bytes exceed the length prefix's maximum of ${maxBytes.inWholeBytes}",
    )

/** The field at [fieldPath] is null although its `@When` [condition] holds. */
class WhenFieldMissingException(
    fieldPath: String,
    val condition: String,
) : EncodeException(fieldPath, "@When(\"$condition\") holds but the field is null")
