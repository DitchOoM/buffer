package com.ditchoom.buffer.flow

import com.ditchoom.buffer.ReadBuffer
import kotlin.time.Duration

/**
 * The read half of a byte stream.
 *
 * The deadline policy lives on the type as a [readPolicy] **val**, not as a defaulted parameter
 * value. The only abstract operation is [read] with an explicit [deadline]; the no-arg [read]
 * is a non-abstract convenience that consults [readPolicy]. Because [readPolicy] is a `val`,
 * an implementation can override it (`override val readPolicy = ReadPolicy.UntilClosed`) — which a
 * default parameter value can never be. That is what makes the persistent-stream timeout footgun
 * structurally impossible.
 */
interface ByteSource {
    val isOpen: Boolean

    /** The read deadline policy for this source. Override per implementation; see [ReadPolicy]. */
    val readPolicy: ReadPolicy

    /**
     * Reads the next chunk of bytes, waiting at most [deadline].
     *
     * @return [ReadResult.Data] with the bytes, or the [ReadResult.End]: [ReadResult.End.PeerFinished]
     *   on a clean EOF, [ReadResult.End.PeerReset] with the peer's code if it reset the stream.
     */
    suspend fun read(deadline: Duration): ReadResult

    /** Reads the next chunk using the injected [readPolicy] — no inherited-default deadline. */
    suspend fun read(): ReadResult = read(readPolicy.toDeadline())
}

/**
 * The write half of a byte stream.
 *
 * Mirrors [ByteSource]: the deadline policy is the [writePolicy] **val**, the explicit-deadline
 * overloads are abstract, and the no-arg overloads consult [writePolicy].
 */
@MustUseReturnValues
interface ByteSink {
    val isOpen: Boolean

    /** The write deadline policy for this sink. Override per implementation; see [WritePolicy]. */
    val writePolicy: WritePolicy

    /**
     * Writes [buffer], waiting at most [deadline].
     *
     * **Ownership is not transferred**: the sink borrows [buffer] for the duration of the call and
     * never frees it — the caller frees it, or returns it to its pool, once the call returns. The
     * same rule the datagram send half states (see the payload contract on
     * [DatagramSink][com.ditchoom.buffer.flow.DatagramSink]), and the reason a caller may encode into
     * a pooled or deterministic buffer and release it immediately after writing. A borrowing sink
     * must therefore take no lasting reference on [buffer]: a sink that queues rather than transmits
     * before returning has to copy, because the queued chunk outlives the borrow. Unlike a datagram
     * send, a stream write *does* consume the cursor — the post-write position is the resume point
     * for a partial write's residue.
     *
     * @return number of bytes written
     */
    suspend fun write(
        buffer: ReadBuffer,
        deadline: Duration,
    ): BytesWritten

    /** Writes [buffer] using the injected [writePolicy]. */
    suspend fun write(buffer: ReadBuffer): BytesWritten = write(buffer, writePolicy.toDeadline())

    /**
     * Writes multiple buffers in a single operation (gather write), waiting at most [deadline].
     * Default implementation writes each buffer sequentially, **completing each one before moving to
     * the next** ([writeFully]).
     *
     * That completion is the whole contract of a gather write, and the reason this default cannot
     * simply sum [write] results: [write] may accept a buffer only in PART, so summing-and-advancing
     * would emit the first buffer's prefix immediately followed by the SECOND buffer's bytes, dropping
     * the remainder from the middle of the stream. Callers gather precisely because the pieces are
     * adjacent — a header and its payload — so a hole at that seam splices payload bytes into the
     * region the header just declared.
     *
     * @throws ByteSinkStalledException if the sink stops making progress with bytes still pending.
     */
    suspend fun writeGathered(
        buffers: List<ReadBuffer>,
        deadline: Duration,
    ): BytesWritten {
        var total = 0
        for (buf in buffers) {
            // Count before writing: writeFully drains the buffer, so remaining() is 0 afterwards.
            total += buf.remaining()
            writeFully(buf, deadline)
        }
        return BytesWritten(total)
    }

    /** Gather-writes [buffers] using the injected [writePolicy]. */
    suspend fun writeGathered(buffers: List<ReadBuffer>) = writeGathered(buffers, writePolicy.toDeadline())

    /**
     * Finish/close the **send** side (a stream-level FIN), so the peer sees end-of-send. Idempotent.
     *
     * This is the byte-layer mirror of [Sender.close]: a send-only [ByteSink] must announce its end,
     * while a receive-only [ByteSource] only discovers it (via [ReadResult.End.PeerFinished]). Defaults to a no-op
     * so a simple sink (e.g. a test recorder) needs nothing; real send streams (QUIC / WebTransport uni
     * streams) override it to FIN. A duplex [ByteStream] re-abstracts this as its full-stream [close].
     */
    suspend fun close() {}
}

/**
 * A bidirectional byte stream — the fundamental transport abstraction.
 *
 * Protocol libraries code against this interface. Transport implementations
 * (TCP, QUIC, unix sockets, in-memory) provide it. This enables protocol
 * layering: a [Connection] over one protocol can be adapted back to a
 * [ByteStream] for the next protocol layer.
 *
 * ```
 * ByteStream (TCP) → Connection<WebSocketMessage> → ByteStream (WS binary)
 *     → Connection<MqttPacket>
 * ```
 *
 * The byte trichotomy ([ByteSource] / [ByteSink] / [ByteStream]) mirrors the typed-message
 * trichotomy ([Receiver] / [Sender] / [Connection]) exactly: tightest type per direction, no
 * fake capabilities. A send-only stream is a [ByteSink], not a [ByteStream] with a stubbed read.
 */
interface ByteStream :
    ByteSource,
    ByteSink {
    /** Close the whole stream (re-abstracts [ByteSink.close], which is send-side-only). */
    override suspend fun close()
}

/**
 * A [ByteStream] that can finish its **send** side independently of its read side.
 *
 * [shutdownSend] sends a stream-level end-of-send (e.g. a QUIC FIN) so the peer sees
 * end-of-request, while leaving the read side open to receive the response — the half-close that
 * HTTP/3 request/response needs (RFC 9114 §4). After [shutdownSend], [read] still works; [write] fails.
 */
interface HalfCloseable : ByteStream {
    /** Send a send-side FIN. Idempotent; a no-op once the stream is fully [close]d. */
    suspend fun shutdownSend()
}

/**
 * A byte stream half that can be abruptly **reset** with an application error code — RESET_STREAM on
 * the send side and STOP_SENDING on the receive side (RFC 9000 §19.4/§19.5) — rather than the
 * graceful FIN of [ByteStream.close]. Used by layered protocols to abort a single stream and tell the
 * peer *why* (e.g. an HTTP/3 error code, RFC 9114 §8.1).
 *
 * Deliberately **not** a [ByteStream]: reset is an orthogonal capability that applies to a duplex
 * [ByteStream], a send-only [ByteSink], or a receive-only [ByteSource] alike (a unidirectional QUIC /
 * WebTransport stream is resettable without being bidirectional). Mix it onto whichever direction the
 * stream actually has — `ByteSink, Resettable` for send-only, `ByteSource, Resettable` for receive-only.
 */
interface Resettable {
    /** Abort the stream with [errorCode]. Idempotent; subsequent reads/writes fail like after a close. */
    suspend fun reset(errorCode: Long)
}
