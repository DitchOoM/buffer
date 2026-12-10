package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.codec.DecodeException
import com.ditchoom.buffer.codec.EncodeException

/**
 * The bytes at [bufferPosition] are not a [serialName] document: malformed JSON, a value of the wrong
 * type, a missing required key, an unknown key the [kotlinx.serialization.json.Json] configuration
 * rejects, a constructor refusing the decoded values, or text the codec's
 * [com.ditchoom.buffer.FluentTextPolicy] rejects. [cause] is the underlying report:
 * kotlinx-serialization's, or [com.ditchoom.buffer.MalformedTextException.IllFormedBytes] with the
 * byte offset into the document.
 */
public class KotlinxDecodeException(
    public val serialName: String,
    bufferPosition: Int,
    cause: Throwable,
) : DecodeException(
        serialName,
        bufferPosition,
        "a JSON $serialName document",
        cause.message ?: "an unreadable document",
        cause,
    )

/**
 * A [serialName] value cannot be written as JSON: for example a non-finite double under strict
 * floats, or text the codec's [com.ditchoom.buffer.FluentTextPolicy] rejects
 * ([com.ditchoom.buffer.MalformedTextException.UnpairedSurrogate], with the UTF-16 index into the
 * document). [cause] is the underlying report.
 */
public class KotlinxEncodeException(
    public val serialName: String,
    cause: Throwable,
) : EncodeException(serialName, cause.message ?: "not representable as JSON", cause)
