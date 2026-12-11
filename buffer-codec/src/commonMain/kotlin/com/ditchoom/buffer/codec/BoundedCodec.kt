package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount

/**
 * A [Codec] whose [wireSize] has a maximum: no value of [T] encodes to more than [max] bytes. A place
 * that needs the guarantee, such as a frame inside a packet, takes a [BoundedCodec]; [bounded] checks
 * a codec once and returns one.
 */
interface BoundedCodec<T> : Codec<T> {
    /** The most bytes any value of [T] encodes to. */
    val max: ByteCount get() = wireSize.maximumOrThrow()
}

/** This codec as a [BoundedCodec]: itself when it is one, else a view of it. [UnboundedCodecException] when its range has no maximum. */
fun <T> Codec<T>.bounded(): BoundedCodec<T> {
    if (this is BoundedCodec<T>) return this
    wireSize.maximumOrThrow()
    return BoundedView(this)
}

private class BoundedView<T>(
    private val delegate: Codec<T>,
) : BoundedCodec<T>,
    Codec<T> by delegate

/** The largest size in this range, or [UnboundedCodecException] when it has none. */
internal fun WireSize.maximumOrThrow(): ByteCount =
    fold(
        exact = { it },
        atLeast = { min, _ -> throw UnboundedCodecException(this, min) },
        atMost = { max, _ -> max },
        between = { _, max, _ -> max },
    )

/** A codec whose [wireSize] has no maximum was used where one is required. */
class UnboundedCodecException(
    val wireSize: WireSize,
    val min: ByteCount,
) : IllegalArgumentException("a bounded codec needs a maximum size, but its range is at least $min with none: $wireSize")
