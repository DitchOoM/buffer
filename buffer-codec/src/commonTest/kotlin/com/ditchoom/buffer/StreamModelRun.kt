@file:OptIn(InternalBufferApi::class, RawPoolApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.Decoder
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.readFrame
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.pool.foreignByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentCount
import com.ditchoom.buffer.pool.segmentsAppendShared
import com.ditchoom.buffer.pool.segmentsBegin
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.stream.StreamTransform
import com.ditchoom.buffer.stream.append
import kotlin.coroutines.cancellation.CancellationException

/** What the stream did and the list of bytes did not. */
internal class ModelMismatch(
    message: String,
    cause: Throwable? = null,
) : AssertionError(message + (cause?.let { ": $it" } ?: ""))

/**
 * Runs one [Program] against a stream and against a list of bytes, side by side.
 *
 * After every step the two hold as many bytes, each open block still reads its own bytes, each ended one is refused, what the app was
 * given still reads its bytes, and every buffer that is in the pool at that moment is overwritten: whoever still reads one finds
 * [POISON], which no byte of a stream is.
 */
internal class ModelRun(
    private val program: Program,
) {
    private var made = 0
    private val memory = BufferFactory.Default
    private val pool =
        BufferPool(
            if (program.sharedPool) ThreadingMode.MultiThreaded else ThreadingMode.SingleThreaded,
            maxPoolSize = 1024,
            defaultBufferSize = MODEL_CHUNK.bytes,
            factory =
                object : BufferFactory by memory {
                    override fun allocate(
                        size: ByteCount,
                        byteOrder: ByteOrder,
                    ): PlatformBuffer = memory.allocate(size, byteOrder).also { made++ }
                },
        )
    private val order = if (program.littleEndian) ByteOrder.LITTLE_ENDIAN else ByteOrder.BIG_ENDIAN
    private val stream =
        StreamProcessor.create(pool, order, if (program.observed) StreamTransform.observing { } else StreamTransform.None)

    // The model: the bytes the stream holds, and where its pieces end, counted from the first byte ever appended.
    private val bytes = ArrayDeque<Byte>()
    private val edges = ArrayDeque<Int>()
    private var consumed = 0
    private var written = 0

    private val openHandles = openSegmentCount()
    private val blocks = ArrayList<OpenBlock>()
    private val ended = ArrayList<ReadBuffer>()
    private var endedSeen = 0
    private val owned = ArrayDeque<Owned>()
    private val outside = ArrayList<OutsideBuffer>()

    /** An [Storage.AppBuffer] was appended: a slice of it lasts as long as the buffer, which the stream frees when it is past it. */
    private var holdsAppMemory = false

    /** Bytes lent to a block that is running. */
    private class OpenBlock(
        val view: ReadBuffer,
        val bytes: List<Byte>,
    ) {
        var read = 0
        val slices = ArrayList<Pair<ReadBuffer, List<Byte>>>()
    }

    /** Something the stream gave the app, which keeps its bytes until the app gives it back. */
    private class Owned(
        val bytes: List<Byte>,
        val read: () -> List<Byte>,
        val free: () -> Unit,
    )

    /** Memory that is not the pool's, overwritten when it is given back. */
    private class OutsideBuffer(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner {
        var given = 0

        override fun freeNativeMemory() {
            given++
            inner.poison()
        }
    }

    /** What a block of the program throws, and how many blocks end with it. */
    private class Stopped : RuntimeException("the block stops")

    private class PassedOn(
        val thrown: Throwable,
    )

    fun run() {
        try {
            runSteps(program.steps)
            finishUp()
        } catch (e: ModelMismatch) {
            throw e
        } catch (e: Throwable) {
            throw ModelMismatch("threw", e)
        }
    }

    private fun runSteps(steps: List<Step>) {
        for (step in steps) {
            try {
                perform(step)
                check()
            } catch (e: ModelMismatch) {
                throw ModelMismatch("${e.message}\n    at $step")
            }
        }
    }

    private fun perform(step: Step) {
        when (step) {
            is Step.Append -> append(step.storage, List(step.size) { nextByte() })
            is Step.Read -> read(step.kind, resolve(step.amount))
            is Step.Peek -> peek(step.kind, resolve(step.offset), step.size)
            is Step.Block -> block(step)
            is Step.ReadLent ->
                blocks.getOrNull(blocks.size - 1 - step.out)?.let { block ->
                    val n = minOf(step.size, block.bytes.size - block.read)
                    same("the block's own read", block.bytes.subList(block.read, block.read + n), List(n) { block.view.readByte() })
                    block.read += n
                }
            is Step.SliceLent ->
                blocks.getOrNull(blocks.size - 1 - step.out)?.let { block ->
                    block.slices += block.view.slice() to block.bytes.drop(block.read)
                }
            Step.FreeOldest -> owned.removeFirstOrNull()?.free?.invoke()
            Step.Release -> release()
        }
    }

    private fun release() {
        stream.release()
        consumed += bytes.size
        bytes.clear()
        edges.clear()
    }

    // ---- appending

    private fun nextByte(): Byte = (written++ % 100 + 1).toByte()

    private fun ReadWriteBuffer.filled(content: List<Byte>): ReadWriteBuffer {
        for (byte in content) writeByte(byte)
        resetForRead()
        return this
    }

    private fun outsideBuffer(content: List<Byte>): OutsideBuffer {
        val buffer = OutsideBuffer(BufferFactory.managed().allocate(content.size.bytes))
        buffer.filled(content)
        outside += buffer
        return buffer
    }

    private fun chain(content: List<Byte>): ByteSegments {
        val chain = ChainedWriteBuffer(pool)
        for (byte in content) chain.writeByte(byte)
        return (chain.seal() as ChainSeal.Fits).segments
    }

    private fun foreign(runs: List<List<Byte>>): ByteSegments =
        foreignByteSegments(runs.map { outsideBuffer(it) }) { (it as OutsideBuffer).freeNativeMemory() }

    private fun fromAStream(
        content: List<Byte>,
        run: (List<Byte>) -> ByteSegments,
    ) {
        appended(content)
        val other = StreamProcessor.create(pool)
        other.append(run(listOf(FOREIGN) + content + FOREIGN))
        val given = other.readBuffer(content.size + 1)
        given.readByte()
        stream.append(given)
        other.release()
    }

    private fun append(
        storage: Storage,
        content: List<Byte>,
    ) {
        when (storage) {
            Storage.PoolBuffer -> appended(content).also { stream.append(pool.acquire(content.size.bytes).filled(content)) }
            Storage.PoolSlice -> {
                appended(content)
                val whole = pool.acquire((content.size + 3).bytes).filled(List(3) { FOREIGN } + content) as PlatformBuffer
                whole.position(3)
                stream.append(whole.slice())
                whole.freeNativeMemory()
            }
            Storage.AppBuffer -> {
                appended(content)
                holdsAppMemory = true
                stream.append(outsideBuffer(content))
            }
            Storage.FromAStream ->
                fromAStream(content) { byteSegmentsOfChunk(pool.acquire(it.size.bytes).filled(it)) }
            Storage.ForeignFromAStream -> fromAStream(content) { foreign(listOf(it)) }
            Storage.Run -> {
                appended(content)
                stream.append(byteSegmentsOfChunk(pool.acquire(content.size.bytes).filled(content)))
            }
            Storage.Chain -> {
                appended(content, MODEL_CHUNK)
                stream.append(chain(content))
            }
            Storage.SharedChain -> {
                appended(content, MODEL_CHUNK)
                val segments = chain(content)
                own(content, segments.share())
                stream.append(segments)
            }
            Storage.ChainTwice -> {
                val segments = chain(content)
                val again = segments.share()
                appended(content, MODEL_CHUNK)
                stream.append(segments)
                appended(content, MODEL_CHUNK)
                stream.append(again)
            }
            Storage.SplitRun -> {
                val third = maxOf(1, content.size / 3)
                appended(content, third)
                val whole = byteSegmentsOfChunk(pool.acquire(content.size.bytes).filled(content))
                val split = segmentsBegin()
                for (from in content.indices step third) {
                    segmentsAppendShared(
                        split,
                        handleOf(whole),
                        0,
                        from,
                        minOf(
                            third,
                            content.size - from,
                        ),
                    )
                }
                whole.close()
                stream.append(byteSegmentsOf(split))
            }
            Storage.Foreign -> {
                val third = maxOf(1, content.size / 3)
                appended(content, third)
                stream.append(foreign(content.chunked(third)))
            }
        }
    }

    private fun appended(
        content: List<Byte>,
        run: Int = content.size,
    ) {
        for (piece in content.chunked(run)) {
            bytes.addAll(piece)
            edges.addLast(consumed + bytes.size)
        }
    }

    // ---- reading

    private fun resolve(amount: Amount): Int =
        when (amount) {
            is Amount.Bytes -> amount.n
            is Amount.ToEdge -> if (edges.isEmpty()) 0 else edges[minOf(amount.ahead, edges.size - 1)] - consumed + amount.more
        }.coerceIn(0, bytes.size)

    private fun take(n: Int): List<Byte> {
        val taken = List(n) { bytes.removeFirst() }
        consumed += n
        while (edges.isNotEmpty() && edges.first() <= consumed) edges.removeFirst()
        return taken
    }

    private fun assembled(content: List<Byte>): Long =
        (if (program.littleEndian) content.reversed() else content).fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xFF) }

    private fun read(
        kind: ReadKind,
        amount: Int,
    ) {
        when (kind) {
            ReadKind.Byte -> if (bytes.size >= 1) same("readByte", take(1)[0], stream.readByte())
            ReadKind.Short -> if (bytes.size >= 2) same("readShort", assembled(take(2)), stream.readShort().toLong())
            ReadKind.Int -> if (bytes.size >= 4) same("readInt", assembled(take(4)), stream.readInt().toLong())
            ReadKind.Long -> if (bytes.size >= 8) same("readLong", assembled(take(8)), stream.readLong())
            ReadKind.Skip -> take(amount).also { stream.skip(amount) }
            ReadKind.Segments -> own(take(amount), stream.readSegments(amount))
            ReadKind.Buffer -> own(take(amount), stream.readBuffer(amount))
        }
    }

    private fun peek(
        kind: PeekKind,
        offset: Int,
        size: Int,
    ) {
        fun expected(n: Int) = bytes.drop(offset).take(n)

        fun holds(n: Int) = offset + n <= bytes.size
        when (kind) {
            PeekKind.Byte -> if (holds(1)) same("peekByte", expected(1)[0], stream.peekByte(offset))
            PeekKind.Short -> if (holds(2)) same("peekShort", assembled(expected(2)), stream.peekShort(offset).toLong())
            PeekKind.Int -> if (holds(4)) same("peekInt", assembled(expected(4)), stream.peekInt(offset).toLong())
            PeekKind.Long -> if (holds(8)) same("peekLong", assembled(expected(8)), stream.peekLong(offset))
            PeekKind.Buffer ->
                stream.peekBuffer(offset, size)?.let { own(expected(size), it) }
                    ?: same("bytes past the peek", 0, bytes.size - offset)
            PeekKind.Mismatch -> {
                val pattern = bytes.take(size)
                if (pattern.isNotEmpty()) {
                    val buffer = BufferFactory.managed().allocate(pattern.size.bytes)
                    same("peekMismatch", -1, stream.peekMismatch(buffer.filled(pattern)))
                }
            }
        }
    }

    private fun own(
        content: List<Byte>,
        buffer: ReadBuffer,
    ) {
        same("a buffer's size", content.size, buffer.remaining())
        owned += Owned(content, { List(content.size) { buffer[buffer.position() + it] } }, { buffer.freeIfNeeded() })
        if (holdsAppMemory) {
            val last = owned.removeLast()
            same("a buffer", content, last.read())
            last.free()
        }
    }

    private fun own(
        content: List<Byte>,
        segments: ByteSegments,
    ) {
        owned += Owned(content, { segments.content() }, { segments.close() })
    }

    private fun ByteSegments.content(): List<Byte> {
        val content = ArrayList<Byte>()
        forEachRun { run -> repeat(run.remaining()) { content += run[run.position() + it] } }
        return content
    }

    // ---- blocks

    private fun block(step: Step.Block) {
        val amount = resolve(step.amount)
        if (step.kind == BlockKind.Frame && amount == 0) return // no frame is empty
        val content = take(amount)
        val toThrow: Throwable = if (step.end == BlockEnd.Cancelled) CancellationException("cancelled") else Stopped()
        val result = Any()
        var ownThrow: PassedOn? = null
        val body: (ReadBuffer) -> Any = { view ->
            val block = OpenBlock(view, content)
            blocks += block
            check()
            try {
                runSteps(step.body)
                if (step.end != BlockEnd.Returns) throw toThrow
            } catch (e: ModelMismatch) {
                throw e
            } catch (e: Throwable) {
                ownThrow = PassedOn(e)
                throw e
            } finally {
                blocks.removeAt(blocks.size - 1)
                ended += view
                for ((slice, _) in block.slices) ended += slice
            }
            result
        }
        try {
            val got =
                when (step.kind) {
                    BlockKind.ScopedRead -> stream.readBufferScoped(amount) { body(this) }
                    BlockKind.Frame -> FrameOf(amount, body).readFrame(stream)
                }
            if (got !== result) throw ModelMismatch("the read gave $got, not the block's result")
        } catch (e: ModelMismatch) {
            throw e
        } catch (e: Throwable) {
            if (e !== ownThrow?.thrown) throw ModelMismatch("the read threw, not the block", e)
            if (step.end == BlockEnd.ThrowsThrough && blocks.isNotEmpty()) {
                check()
                throw e
            }
        }
    }

    private class FrameOf(
        private val size: Int,
        private val body: (ReadBuffer) -> Any,
    ) : Decoder<Any>,
        FrameDetector {
        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ): Any = body(buffer)

        override fun frameSize(
            stream: StreamProcessor,
            baseOffset: Int,
        ): FrameSize = FrameSize.declared(0, size.toLong())
    }

    // ---- what holds after every step

    private fun check() {
        overwriteWhatIsFree()
        same("available()", bytes.size, stream.available())
        for (block in blocks) {
            val left = block.bytes.subList(block.read, block.bytes.size)
            same("bytes left for a block", left.size, block.view.remaining())
            same("a block", left, block.view.unread())
            for ((slice, content) in block.slices) same("a slice of a block", content, slice.unread())
        }
        // Looked at once here and once when the program is over: a refusal is a throwable, the one thing here that costs time.
        while (endedSeen < ended.size) {
            val view = ended[endedSeen++]
            if (!isRefused { view.readByte() }) throw ModelMismatch("bytes of an ended block")
        }
        for (thing in owned) same("what the app holds", thing.bytes, thing.read())
        for (buffer in outside) if (buffer.given > 1) throw ModelMismatch("a buffer given back ${buffer.given} times")
    }

    private fun ReadBuffer.unread(): List<Byte> = List(remaining()) { this[position() + it] }

    private fun isRefused(use: () -> Unit): Boolean =
        try {
            use()
            false
        } catch (_: IllegalStateException) {
            true
        }

    /** Takes every buffer the pool has, writes [POISON] over it, and gives it back. */
    private fun overwriteWhatIsFree() {
        val free = ArrayList<PlatformBuffer>()
        while (pool.stats().currentPoolSize > 0) free += pool.acquireRaw(1.bytes)
        for (i in free.indices) for (j in 0 until i) if (free[i] === free[j]) throw ModelMismatch("a buffer is in the pool twice")
        for (buffer in free) buffer.poison()
        for (buffer in free) pool.releaseRaw(buffer)
    }

    private fun <T> same(
        what: String,
        expected: T,
        actual: T,
    ) {
        if (expected != actual) throw ModelMismatch("$what: expected $expected, got $actual")
    }

    /** Reads what is left, gives everything back, and looks whether all of it arrived, once. */
    private fun finishUp() {
        same("the rest of the stream", bytes.toList(), List(bytes.size) { stream.readByte() })
        release()
        while (owned.isNotEmpty()) owned.removeFirst().free()
        same("buffers in the pool at the end, of those made", made, pool.stats().currentPoolSize)
        if (!holdsAppMemory) same("buffers of others given back", outside.size, outside.sumOf { it.given })
        same("segment handles still open", openHandles, openSegmentCount())
        if (!ended.all { isRefused { it[0] } }) throw ModelMismatch("bytes of an ended block, at the end")
        overwriteWhatIsFree()
        pool.trim()
    }

    private companion object {
        /** In front of a slice that starts behind bytes that are not the stream's. */
        const val FOREIGN: Byte = 0x7F
    }
}

/** What overwrites memory that was given back: no byte of a model's stream. */
private const val POISON: Byte = -1

private fun PlatformBuffer.poison() {
    resetForWrite()
    fill(POISON)
}
