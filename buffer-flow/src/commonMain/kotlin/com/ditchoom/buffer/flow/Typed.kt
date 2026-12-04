package com.ditchoom.buffer.flow

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.codec.Frame
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.WireSizeMismatchException
import com.ditchoom.buffer.codec.readFrame
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.stream.StreamProcessor

/**
 * The receive half of a typed byte stream: messages framed and decoded from the bytes, pulled one at a
 * time, with the stream's end as a value.
 *
 * Not safe for concurrent receives; confine it to one coroutine, like the [ByteSource] under it.
 */
interface TypedSource<out T> {
    /**
     * Decodes the next message and runs [block] on it while the message's bytes are still held, so a
     * decoder that returns views into them is safe here; keep nothing from them past [block].
     *
     * @return [Received.Value] with [block]'s answer, or the [ReadResult.End] the stream reached once
     *   every whole message before it was delivered. Every later call answers the same end.
     */
    suspend fun <R> receive(block: (T) -> R): Received<R>

    /**
     * Hands each message to [each] until the stream ends, and returns how it ended. [each] runs after the
     * message's bytes are released, so it is for decoders that return owned values. [each] may suspend
     * (emit to a flow, send to a channel): the next message is not read until it returns.
     */
    suspend fun receiveEach(each: suspend (T) -> Unit): ReadResult.End {
        while (true) {
            when (val got = receive { it }) {
                is Received.Value -> each(got.value)
                is ReadResult.End -> return got
            }
        }
    }
}

/**
 * A typed byte stream: [TypedSource] for receiving, [Sender] for sending. [close] closes the whole
 * stream and frees what the typed view held for it.
 */
interface TypedStream<T> :
    TypedSource<T>,
    Sender<T> {
    override val id: Long

    /** Close the whole stream (re-abstracts [Sender.close], which is send-side-only). */
    override suspend fun close()
}

/**
 * Views this byte source as a [TypedSource] of [T], framed by [codec]'s generated
 * [peekFrameSize][com.ditchoom.buffer.codec.FrameDetector.peekFrameSize] and decoded with it.
 *
 * Bytes read past a whole message are kept for the next [TypedSource.receive], so receives can stop and
 * resume at any point (a cancelled receive loses nothing). They are released when the stream ends; a
 * caller that stops before the end leaves the kept bytes to the collector, as [BufferedByteSource] does.
 *
 * @param codec the frame codec; must support frame detection (a self-delimiting wire format).
 * @param context decode context threaded to the codec (default [DecodeContext.Empty]).
 * @param frameByteOrder byte order for the framing [StreamProcessor]'s scalar peeks
 *   (default [ByteOrder.BIG_ENDIAN], the network default).
 */
public fun <T> ByteSource.typed(
    codec: Codec<T>,
    context: DecodeContext = DecodeContext.Empty,
    frameByteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): TypedSource<T> = CodecSource(this, codec, context, frameByteOrder)

/**
 * Views this byte sink as a [Sender] of [T]: each message is encoded with [codec] into one buffer the
 * sender keeps and reuses, then written in full. [Sender.close] frees that buffer and closes the sink
 * (send-side FIN). Not safe for concurrent sends, like the [ByteSink] under it.
 *
 * @param codec the frame codec used to encode outbound messages.
 * @param factory allocator for the encode buffer (default [BufferFactory.Default]).
 * @param context encode context threaded to the codec (default [EncodeContext.Empty]).
 */
public fun <T> ByteSink.typed(
    codec: Codec<T>,
    factory: BufferFactory = BufferFactory.Default,
    context: EncodeContext = EncodeContext.Empty,
): Sender<T> = CodecSink(this, codec, factory, context, id = 0L)

/**
 * Views this bidirectional [ByteStream] as a [TypedStream] of [T]: the receive half is
 * [ByteSource.typed], the send half [ByteSink.typed].
 *
 * Because [ByteStream] is more specific than [ByteSource] / [ByteSink], `stream.typed(codec)` resolves
 * here; upcast first for only one half.
 *
 * @param codec the frame codec used for both directions.
 * @param factory allocator for the encode buffer (default [BufferFactory.Default]).
 * @param decodeContext decode context threaded to the codec (default [DecodeContext.Empty]).
 * @param encodeContext encode context threaded to the codec (default [EncodeContext.Empty]).
 * @param frameByteOrder byte order for the framing [StreamProcessor] (default [ByteOrder.BIG_ENDIAN]).
 */
public fun <T> ByteStream.typed(
    codec: Codec<T>,
    factory: BufferFactory = BufferFactory.Default,
    decodeContext: DecodeContext = DecodeContext.Empty,
    encodeContext: EncodeContext = EncodeContext.Empty,
    frameByteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
): TypedStream<T> = CodecStream(this, codec, factory, decodeContext, encodeContext, frameByteOrder)

private class CodecSource<T>(
    private val source: ByteSource,
    private val codec: Codec<T>,
    private val context: DecodeContext,
    frameByteOrder: ByteOrder,
) : TypedSource<T> {
    private val pool = BufferPool()
    private val processor = StreamProcessor.create(pool, frameByteOrder)
    private var phase: Phase = Phase.Reading

    override suspend fun <R> receive(block: (T) -> R): Received<R> {
        while (true) {
            when (val now = phase) {
                Phase.Reading -> Unit
                is Phase.Over -> return now.end
                Phase.Closed -> return afterOwnClose()
            }
            // Every whole message already held goes out before the next transport read.
            when (val frame = codec.readFrame(processor, context, block)) {
                is Frame.Value -> return Received.Value(frame.value)
                Frame.NeedsMoreData -> Unit
            }
            when (val result = source.read()) {
                is ReadResult.Data -> processor.append(result.buffer)
                is ReadResult.End -> {
                    // Only a partial message can be held once the stream ends.
                    phase = Phase.Over(result)
                    release()
                }
            }
        }
    }

    override suspend fun receiveEach(each: suspend (T) -> Unit): ReadResult.End {
        while (true) {
            when (val now = phase) {
                Phase.Reading -> Unit
                is Phase.Over -> return now.end
                Phase.Closed -> return afterOwnClose()
            }
            while (true) {
                val frame = codec.readFrame(processor, context)
                if (frame !is Frame.Value) break
                each(frame.value)
            }
            when (val result = source.read()) {
                is ReadResult.Data -> processor.append(result.buffer)
                is ReadResult.End -> {
                    phase = Phase.Over(result)
                    release()
                }
            }
        }
    }

    /** This side closed the stream: what was held is gone, and the source answers for itself. */
    fun close() {
        if (phase != Phase.Reading) return
        phase = Phase.Closed
        release()
    }

    private suspend fun afterOwnClose(): ReadResult.End {
        while (true) {
            when (val result = source.read()) {
                is ReadResult.Data -> result.buffer.freeIfNeeded()
                is ReadResult.End -> return result
            }
        }
    }

    private fun release() {
        processor.release()
        pool.clear()
    }

    private sealed interface Phase {
        data object Reading : Phase

        class Over(
            val end: ReadResult.End,
        ) : Phase

        data object Closed : Phase
    }
}

private class CodecSink<T>(
    private val sink: ByteSink,
    private val codec: Encoder<T>,
    private val factory: BufferFactory,
    private val context: EncodeContext,
    override val id: Long,
) : Sender<T> {
    private var scratch: Scratch = Scratch.None

    override suspend fun send(message: T) {
        val buffer = encode(message)
        try {
            // writeFully, never a bare write: a sink may accept only PART of the buffer, and for a
            // self-framing codec the dropped tail is corruption rather than loss — the peer reads on
            // to the length this message already declared and swallows whatever follows.
            sink.writeFully(buffer)
        } finally {
            freeIfOneOff(buffer)
        }
    }

    override suspend fun close() {
        releaseScratch()
        sink.close()
    }

    fun releaseScratch() {
        val now = scratch
        scratch = Scratch.Closed
        if (now is Scratch.Held) now.buffer.freeNativeMemory()
    }

    /**
     * Encodes [message] into the kept buffer (a one-off one past [MAX_KEPT_BYTES]) and returns it
     * positioned for reading. A `BackPatch` encoder that overflows runs again in twice the room; an
     * `Exact` one must write exactly what it stated.
     */
    private fun encode(message: T): PlatformBuffer {
        val size = codec.wireSize(message, context)
        var needed =
            when (size) {
                is WireSize.Exact -> maxOf(size.bytes, 1)
                WireSize.BackPatch -> maxOf(codec.sizeHint(message, context), 1)
            }
        while (true) {
            val buffer = room(needed)
            buffer.resetForWrite()
            try {
                codec.encode(buffer, message, context)
            } catch (overflow: BufferOverflowException) {
                val room = buffer.limit()
                freeIfOneOff(buffer)
                when (size) {
                    is WireSize.Exact -> throw WireSizeMismatchException(size.bytes, room, overflow)
                    WireSize.BackPatch -> {
                        if (room >= MAX_ENCODE_BYTES) throw overflow
                        needed = minOf(room * 2, MAX_ENCODE_BYTES)
                        continue
                    }
                }
            } catch (failure: Throwable) {
                freeIfOneOff(buffer)
                throw failure
            }
            if (size is WireSize.Exact && buffer.position() != size.bytes) {
                val written = buffer.position()
                freeIfOneOff(buffer)
                throw WireSizeMismatchException(size.bytes, written)
            }
            buffer.resetForRead()
            return buffer
        }
    }

    /** At least [bytes] of room: the kept buffer, grown when short, or a one-off buffer past [MAX_KEPT_BYTES]. */
    private fun room(bytes: Int): PlatformBuffer {
        val now = scratch
        if (bytes > MAX_KEPT_BYTES || now == Scratch.Closed) return factory.allocate(bytes)
        if (now is Scratch.Held && now.buffer.capacity >= bytes) return now.buffer
        if (now is Scratch.Held) now.buffer.freeNativeMemory()
        val grown = factory.allocate(keptCapacity(bytes))
        scratch = Scratch.Held(grown)
        return grown
    }

    private fun freeIfOneOff(buffer: PlatformBuffer) {
        val now = scratch
        if (now !is Scratch.Held || now.buffer !== buffer) buffer.freeNativeMemory()
    }

    private sealed interface Scratch {
        /** Nothing sent yet. */
        data object None : Scratch

        class Held(
            val buffer: PlatformBuffer,
        ) : Scratch

        /** Closed: a later send encodes into a one-off buffer and the sink answers it. */
        data object Closed : Scratch
    }
}

/** The kept buffer's size for a message of [bytes]: the next power of two from [MIN_KEPT_BYTES]. */
private fun keptCapacity(bytes: Int): Int {
    var capacity = MIN_KEPT_BYTES
    while (capacity < bytes) capacity = capacity shl 1
    return minOf(capacity, MAX_KEPT_BYTES)
}

private class CodecStream<T>(
    private val stream: ByteStream,
    codec: Codec<T>,
    factory: BufferFactory,
    decodeContext: DecodeContext,
    encodeContext: EncodeContext,
    frameByteOrder: ByteOrder,
) : TypedStream<T> {
    private val sender = CodecSink(stream, codec, factory, encodeContext, id = 0L)
    private val receiver = CodecSource(stream, codec, decodeContext, frameByteOrder)

    override val id: Long get() = 0L

    override suspend fun send(message: T) = sender.send(message)

    override suspend fun <R> receive(block: (T) -> R): Received<R> = receiver.receive(block)

    override suspend fun receiveEach(each: suspend (T) -> Unit): ReadResult.End = receiver.receiveEach(each)

    override suspend fun close() {
        sender.releaseScratch()
        receiver.close()
        stream.close()
    }
}

/** Smallest kept encode buffer. */
private const val MIN_KEPT_BYTES = 256

/** A message larger than this is encoded into a one-off buffer, so one large send does not pin its size. */
private const val MAX_KEPT_BYTES = 64 * 1024

/** Ceiling for a `BackPatch` encode's room, matching `encodeToPlatformBuffer`. */
private const val MAX_ENCODE_BYTES = 1 shl 30
