package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount

/*
 * Failures a generated decode reports. Each is its own type with its numbers as fields, and the
 * message is built here, so the generated decode method carries only the `throw` and stays small
 * enough for the JIT to inline.
 */

/** A frame declared [declaredBytes] of body but only [availableBytes] are buffered. */
class FramedBodyTruncatedException(
    fieldPath: String,
    bufferPosition: Int,
    val declaredBytes: ByteCount,
    val availableBytes: ByteCount,
) : DecodeException(
        fieldPath,
        bufferPosition,
        "a fully-buffered ${declaredBytes.inWholeBytes}-byte framed body",
        "${availableBytes.inWholeBytes} bytes available",
    )

/** A frame declared [declaredBytes] of body but its fields consumed [consumedBytes]. */
class FramedBodyLengthMismatchException(
    fieldPath: String,
    bufferPosition: Int,
    val declaredBytes: ByteCount,
    val consumedBytes: ByteCount,
) : DecodeException(
        fieldPath,
        bufferPosition,
        "body to consume ${declaredBytes.inWholeBytes} bytes",
        "${consumedBytes.inWholeBytes} bytes",
    )

/** A length on the wire claims [regionBytes], more than the [availableBytes] its enclosing bound holds. */
class RegionPastLimitException(
    fieldPath: String,
    bufferPosition: Int,
    val regionBytes: ByteCount,
    val availableBytes: ByteCount,
) : DecodeException(
        fieldPath,
        bufferPosition,
        "a ${regionBytes.inWholeBytes}-byte bounded region within the enclosing limit",
        "${availableBytes.inWholeBytes} bytes available",
    )
