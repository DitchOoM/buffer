package com.ditchoom.buffer.codec

/*
 * Failures a generated decode reports. Each is its own type with its numbers as fields, and the
 * message is built here, so the generated decode method carries only the `throw` and stays small
 * enough for the JIT to inline.
 */

/** A frame declared [declaredBytes] of body but only [availableBytes] are buffered. */
class FramedBodyTruncatedException(
    fieldPath: String,
    bufferPosition: Int,
    val declaredBytes: Long,
    val availableBytes: Int,
) : DecodeException(fieldPath, bufferPosition, "a fully-buffered $declaredBytes-byte framed body", "$availableBytes bytes available")

/** A frame declared [declaredBytes] of body but its fields consumed [consumedBytes]. */
class FramedBodyLengthMismatchException(
    fieldPath: String,
    bufferPosition: Int,
    val declaredBytes: Long,
    val consumedBytes: Int,
) : DecodeException(fieldPath, bufferPosition, "body to consume $declaredBytes bytes", "$consumedBytes bytes")

/** A length on the wire claims [regionBytes], more than the [availableBytes] its enclosing bound holds. */
class RegionPastLimitException(
    fieldPath: String,
    bufferPosition: Int,
    val regionBytes: Int,
    val availableBytes: Int,
) : DecodeException(
        fieldPath,
        bufferPosition,
        "a $regionBytes-byte bounded region within the enclosing limit",
        "$availableBytes bytes available",
    )
