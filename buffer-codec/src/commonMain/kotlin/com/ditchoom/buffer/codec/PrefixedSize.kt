package com.ditchoom.buffer.codec

/**
 * The size of a [body] written behind a length prefix this codec encodes: the prefix and the body added, the prefix
 * sized exactly (its width may follow the byte count, as a varint does) when the body's size is exact, and by this
 * codec's own range otherwise.
 */
public fun Codec<UInt>.sizeBehindPrefix(
    body: WireSize,
    context: EncodeContext,
): WireSize =
    if (body.isExact) {
        wireSize(body.min.inWholeBytes.toUInt(), context) + body
    } else {
        wireSize + body
    }
