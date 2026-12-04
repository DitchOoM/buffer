package com.ditchoom.buffer.codec

/**
 * An encoder stated `WireSize.Exact(statedBytes)` and wrote a different count. The statement is a
 * promise callers size memory by, so breaking it is the encoder's bug.
 *
 * [writtenBytes] is what the encoder had written when it was caught: its final count when it stopped
 * short or long inside the room it was given, or the size of that room when it ran past it (then
 * [cause] is the `BufferOverflowException`).
 */
public class WireSizeMismatchException(
    public val statedBytes: Int,
    public val writtenBytes: Int,
    cause: Throwable? = null,
) : EncodeException(
        fieldPath = "<value>",
        reason = "stated WireSize.Exact($statedBytes) but wrote $writtenBytes bytes",
        cause = cause,
    )
