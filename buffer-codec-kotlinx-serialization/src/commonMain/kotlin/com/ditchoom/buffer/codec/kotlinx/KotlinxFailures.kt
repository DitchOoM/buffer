package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeException

/**
 * The bytes at [bufferPosition] are not a [serialName] document: malformed JSON, a value of the wrong
 * type, a missing required key, an unknown key the [kotlinx.serialization.json.Json] configuration
 * rejects, or a constructor refusing the decoded values. [cause] is kotlinx-serialization's own report.
 */
public class KotlinxDecodeException(
    public val serialName: String,
    bufferPosition: Int,
    cause: IllegalArgumentException,
) : DecodeException(
        serialName,
        bufferPosition,
        "a JSON $serialName document",
        cause.message ?: "an unreadable document",
        cause,
    )

/** A [serialName] value cannot be written as JSON, for example a non-finite double under strict floats. */
public class KotlinxEncodeException(
    public val serialName: String,
    cause: kotlinx.serialization.SerializationException,
) : EncodeException(serialName, cause.message ?: "not representable as JSON", cause)
