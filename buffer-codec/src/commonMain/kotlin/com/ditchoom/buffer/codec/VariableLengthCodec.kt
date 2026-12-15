package com.ditchoom.buffer.codec

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.stream.StreamProcessor

/**
 * A [Codec] for a self-delimiting, variable-width value — one whose encoded
 * length is not a compile-time constant but is always recoverable from the
 * value (for sizing) and from the leading wire bytes (for framing). QUIC
 * varints (RFC 9000 §16), LEB128, protobuf varints, and similar schemes fit;
 * the buffer library ships none of them — a consumer supplies the encoding and
 * the KSP processor provides encoding-agnostic variable-width plumbing.
 *
 * It is a [FrameDetector]: the width of the value at the front of a stream is
 * what it frames. A consumer implements [Decoder.decode], [Encoder.encode],
 * [encodedLength], [frameSize] and [peekInteger]:
 *  - [encodedLength] returns a plain [Int]: the size of a value already in hand
 *    is total, so [wireSize] is always exact and enclosing messages stay on the
 *    precompute path.
 *  - [frameSize] reports the width of the value starting at `baseOffset` as
 *    `FrameSize.declared(headerBytes = 0, bodyBytes = width)`, or
 *    [FrameSize.NeedsMoreData] while the prefix is too short to tell. Scan the
 *    width with the stream's primitive peeks: that allocates nothing.
 *  - [peekInteger] reports the value at `baseOffset` as a [PeekedInteger], for
 *    generated dispatchers on a varint discriminator; also allocation-free.
 *
 * One correctness invariant the type system can't express: [Encoder.encode]
 * must write exactly [encodedLength] bytes, [frameSize] must report that
 * same width for the encoded value, and [peekInteger] the value [decode] returns
 * (or [PeekedInteger.NotRepresentable]). A round-trip test is the right place to pin
 * this down.
 */
interface VariableLengthCodec<T> :
    Codec<T>,
    FrameDetector {
    /** Bytes [value] encodes to — always known from the value alone. */
    fun encodedLength(value: T): Int

    /**
     * The value at [baseOffset] as a non-negative `Long`, without consuming it; see
     * [PeekedInteger].
     */
    fun peekInteger(
        stream: StreamProcessor,
        baseOffset: Int = 0,
    ): PeekedInteger

    override fun wireSize(
        value: T,
        context: EncodeContext,
    ): WireSize = WireSize.exact(encodedLength(value).bytes)
}
