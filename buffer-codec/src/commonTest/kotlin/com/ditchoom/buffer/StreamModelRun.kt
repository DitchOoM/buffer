@file:OptIn(InternalBufferApi::class, RawPoolApi::class, UnscopedPeekApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.codec.BoundingLengthCodec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.Decoder
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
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
import com.ditchoom.buffer.stream.UnscopedPeekApi
import com.ditchoom.buffer.stream.append
import kotlin.coroutines.cancellation.CancellationException

/** What the stream did and the list of bytes did not. */
internal class ModelMismatch(
    message: String,
    cause: Throwable? = null,
) : AssertionError(message + (cause?.let { ": $it" } ?: ""))

/**
 * Runs one [Program] against two streams of one pool and against two lists of bytes, side by side.
 *
 * After every step the two hold as many bytes, each open block still reads its own bytes, each ended one is refused, what the app was
 * given still reads its bytes, and every buffer that is in the pool at that moment is overwritten: whoever still reads one finds
 * [POISON], which no byte of a stream is.
 *
 * A give-back that throws throws out of the call that caused it, once that call is done with everything else: the bytes are read, and
 * nothing it held stays out of its pool.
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
    private val sides = listOf(Side(program.stage), Side(program.otherStage))

    private var written = 0

    private val openHandles = openSegmentCount()
    private val blocks = ArrayList<OpenBlock>()
    private val ended = ArrayList<ReadBuffer>()
    private var endedSeen = 0
    private val owned = ArrayDeque<Owned>()
    private val outside = ArrayList<OutsideBuffer>()
    private val deterministic = ArrayList<PlatformBuffer>()

    /** What give-backs threw in the call into the library that is running. */
    private var thrown = ArrayList<Throwable>()

    /** The first mismatch, for one that is found inside a give-back: the library may keep what that throws inside another throwable. */
    private var mismatch: ModelMismatch? = null

    /** How many blocks were open when the give-back that is running called back: none of them ends with what is thrown in there. */
    private var outerBlocks = 0

    /** How many give-backs called back. */
    private var calls = 0

    /** Which of the bulk functions looks next: one each time, since every program looks many times. */
    private var look = 0

    /** One stream and the bytes it holds. */
    private inner class Side(
        private val stage: Stage,
    ) {
        /** The bytes the stream holds, and where its pieces end, counted from the first byte ever appended. */
        val bytes = ArrayDeque<Byte>()
        val edges = ArrayDeque<Int>()
        var consumed = 0

        /** The bytes a stage in front of the stream keeps. */
        val kept = ArrayDeque<Byte>()

        val other: Side get() = sides.first { it !== this }

        val stream =
            StreamProcessor.create(
                pool,
                order,
                when (stage) {
                    Stage.None -> StreamTransform.None
                    Stage.Observed -> StreamTransform.observing { }
                    Stage.Rechunked -> StreamTransform.of { next -> Rechunking(pool, next, ::passedOn) }
                    Stage.Withheld -> StreamTransform.of { next -> Withholding(next, ::passedOn) }
                },
            )

        val isEmpty: Boolean get() = bytes.isEmpty() && kept.isEmpty()

        /** [content] is about to be appended, in runs of [run] bytes. */
        fun appended(
            content: List<Byte>,
            run: Int = content.size,
        ) {
            kept.addAll(content)
            if (stage == Stage.None || stage == Stage.Observed) for (piece in content.chunked(maxOf(1, run))) passedOn(piece.size)
        }

        private fun passedOn(count: Int) {
            repeat(count) { bytes.addLast(kept.removeFirst()) }
            if (count > 0) edges.addLast(consumed + bytes.size)
        }

        fun take(n: Int): List<Byte> {
            val taken = List(n) { bytes.removeFirst() }
            consumed += n
            while (edges.isNotEmpty() && edges.first() <= consumed) edges.removeFirst()
            return taken
        }

        fun resolve(amount: Amount): Int =
            when (amount) {
                is Amount.Bytes -> amount.n
                is Amount.ToEdge -> if (edges.isEmpty()) 0 else edges[minOf(amount.ahead, edges.size - 1)] - consumed + amount.more
            }.coerceIn(0, bytes.size)

        fun release() {
            take(bytes.size)
            kept.clear()
            calling { stream.release() }
        }
    }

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
        private val whenGiven: () -> Unit,
    ) : PlatformBuffer by inner {
        var given = 0

        override fun freeNativeMemory() {
            given++
            inner.poison()
            whenGiven()
        }
    }

    /** A buffer that cannot be written to, and neither can its slices. */
    private class ReadOnly(
        val inner: ReadBuffer,
    ) : ReadBuffer by inner {
        override fun slice(byteOrder: ByteOrder): ReadBuffer = ReadOnly(inner.slice(byteOrder))

        override fun slice(
            offset: Int,
            length: Int,
            byteOrder: ByteOrder,
        ): ReadBuffer = ReadOnly(inner.slice(offset, length, byteOrder))
    }

    /** What a give-back of the program throws. */
    private class NotTakenBack : RuntimeException("the memory's owner throws")

    /** What a call into the library came to. */
    private sealed interface Answer<out T> {
        class Got<T>(
            val value: T,
        ) : Answer<T>

        /** A give-back threw, so the caller got nothing. */
        data object Lost : Answer<Nothing>
    }

    /** Runs [call], which throws what the give-backs in it threw, every one of them, and nothing else of its own. */
    private fun <T> calling(call: () -> T): Answer<T> {
        val outer = thrown
        val mine = ArrayList<Throwable>()
        thrown = mine
        try {
            val got = call()
            mismatch?.let { throw it }
            if (mine.isNotEmpty()) throw ModelMismatch("a give-back threw and the call did not")
            return Answer.Got(got)
        } catch (e: Throwable) {
            mismatch?.let { throw it }
            if (e is ModelMismatch) throw e
            val told = e.withSuppressed()
            if (!told.containsAll(mine)) throw ModelMismatch("what a give-back threw is lost", e)
            if (e in mine) return Answer.Lost
            throw e
        } finally {
            thrown = outer
        }
    }

    private fun Throwable.withSuppressed(): List<Throwable> = listOf(this) + suppressedExceptions.flatMap { it.withSuppressed() }

    /** What a give-back does, when the program says so: it uses [side], or throws. */
    private fun actionOf(
        givenBack: GivenBack,
        side: Side,
    ): () -> Unit =
        when (givenBack) {
            GivenBack.Quietly -> ({ })
            GivenBack.Throws -> ({ throw NotTakenBack().also { thrown += it } })
            is GivenBack.Calls -> (
                {
                    calls++
                    val outer = thrown
                    val open = outerBlocks
                    outerBlocks = blocks.size
                    try {
                        check()
                        runSteps(givenBack.steps, side)
                    } catch (e: ModelMismatch) {
                        if (mismatch == null) mismatch = e
                        throw e
                    } finally {
                        thrown = outer
                        outerBlocks = open
                    }
                }
            )
        }

    /** What a block of the program throws, and how many blocks end with it. */
    private class Stopped : RuntimeException("the block stops")

    private class PassedOn(
        val thrown: Throwable,
    )

    fun run() {
        try {
            runSteps(program.steps, sides[0])
            finishUp()
        } catch (e: ModelMismatch) {
            throw e
        } catch (e: Throwable) {
            throw ModelMismatch("threw", e)
        }
    }

    private fun runSteps(
        steps: List<Step>,
        side: Side,
    ) {
        for (step in steps) {
            try {
                perform(step, side)
                check()
            } catch (e: ModelMismatch) {
                throw ModelMismatch("${e.message}\n    at $step")
            }
        }
    }

    private fun perform(
        step: Step,
        side: Side,
    ) {
        when (step) {
            is Step.Append -> append(side, step.storage, List(step.size) { nextByte() }, actionOf(step.givenBack, side))
            is Step.Read -> read(side, step.kind, side.resolve(step.amount))
            is Step.Peek -> peek(side, step.kind, side.resolve(step.offset), step.size)
            is Step.Block -> block(side, step)
            is Step.ReadLent ->
                lentTo(step.out) { block ->
                    val n = minOf(step.size, block.bytes.size - block.read)
                    same("the block's own read", block.bytes.subList(block.read, block.read + n), List(n) { block.view.readByte() })
                    block.read += n
                }
            is Step.SliceLent -> lentTo(step.out) { block -> block.slices += block.view.slice() to block.bytes.drop(block.read) }
            is Step.RewriteLent -> lentTo(step.out) { block -> rewrite(block.view, block.bytes.drop(block.read)) }
            is Step.Elsewhere -> perform(step.step, side.other)
            is Step.Forward -> {
                val content = side.take(side.resolve(step.amount))
                val got = calling { side.stream.readSegments(content.size) }
                if (got is Answer.Got) {
                    side.other.appended(content)
                    calling { side.other.stream.append(got.value) }
                }
            }
            Step.FreeOldest -> owned.removeFirstOrNull()?.let { calling(it.free) }
            Step.Finish -> calling { side.stream.finish() }
            Step.Release -> side.release()
        }
    }

    private inline fun lentTo(
        out: Int,
        use: (OpenBlock) -> Unit,
    ) {
        blocks.getOrNull(blocks.size - 1 - out)?.let(use)
    }

    /** Masks [content] in place and back, then fills it and writes it again: both stay between the position and the limit. */
    private fun rewrite(
        view: ReadBuffer,
        content: List<Byte>,
    ) {
        if (view !is PlatformBuffer) return
        val from = view.position()
        view.xorMask(MASK, 1)
        val mask = List(content.size) { (MASK ushr (24 - (it + 1) % 4 * 8)).toByte() }
        same("masked in place", content.zip(mask) { a, b -> (a.toInt() xor b.toInt()).toByte() }, view.unread())
        view.xorMask(MASK, 1)
        same("masked twice", content, view.unread())
        view.fill(FOREIGN)
        same("the position after a fill", from + content.size, view.position())
        view.position(from)
        same("filled", content.map { FOREIGN }, view.unread())
        for (byte in content) view.writeByte(byte)
        view.position(from)
    }

    // ---- appending

    private fun nextByte(): Byte = (written++ % 100 + 1).toByte()

    private fun ReadWriteBuffer.filled(content: List<Byte>): ReadWriteBuffer {
        for (byte in content) writeByte(byte)
        resetForRead()
        return this
    }

    private fun outsideBuffer(
        content: List<Byte>,
        whenGiven: () -> Unit = {},
    ): OutsideBuffer {
        val buffer = OutsideBuffer(BufferFactory.managed().allocate(content.size.bytes), whenGiven)
        buffer.filled(content)
        outside += buffer
        return buffer
    }

    private fun chain(content: List<Byte>): ByteSegments {
        val chain = ChainedWriteBuffer(pool)
        for (byte in content) chain.writeByte(byte)
        return (chain.seal() as ChainSeal.Fits).segments
    }

    /** Runs over memory of somebody else's. [whenGiven] is what happens when the first of them is given back. */
    private fun foreign(
        runs: List<List<Byte>>,
        whenGiven: () -> Unit,
    ): ByteSegments =
        foreignByteSegments(runs.mapIndexed { i, run -> outsideBuffer(run, if (i == 0) whenGiven else ({ })) }) {
            (it as OutsideBuffer).freeNativeMemory()
        }

    private fun readOnlyForeign(
        content: List<Byte>,
        whenGiven: () -> Unit,
    ): ByteSegments =
        foreignByteSegments(listOf(ReadOnly(outsideBuffer(content, whenGiven)))) {
            ((it as ReadOnly).inner as OutsideBuffer).freeNativeMemory()
        }

    private fun fromAStream(
        side: Side,
        content: List<Byte>,
        run: (List<Byte>) -> ByteSegments,
    ) {
        side.appended(content)
        val another = StreamProcessor.create(pool)
        another.append(run(listOf(FOREIGN) + content + FOREIGN))
        val given = another.readBuffer(content.size + 1)
        given.readByte()
        another.release()
        calling { side.stream.append(given) }
    }

    private fun append(
        side: Side,
        storage: Storage,
        content: List<Byte>,
        whenGiven: () -> Unit,
    ) {
        val stream = side.stream
        val third = maxOf(1, content.size / 3)
        when (storage) {
            Storage.PoolBuffer -> {
                side.appended(content)
                calling { stream.append(pool.acquire(content.size.bytes).filled(content)) }
            }
            Storage.PoolSlice -> {
                side.appended(content)
                val whole = pool.acquire((content.size + 3).bytes).filled(List(3) { FOREIGN } + content) as PlatformBuffer
                whole.position(3)
                val slice = whole.slice()
                whole.freeNativeMemory()
                calling { stream.append(slice) }
            }
            Storage.AppBuffer -> {
                side.appended(content)
                calling { stream.append(outsideBuffer(content, whenGiven)) }
            }
            Storage.Deterministic -> {
                side.appended(content)
                val buffer = BufferFactory.deterministic().allocate(content.size.bytes)
                deterministic += buffer
                calling { stream.append(buffer.filled(content)) }
            }
            Storage.FromAStream -> fromAStream(side, content) { byteSegmentsOfChunk(pool.acquire(it.size.bytes).filled(it)) }
            Storage.ForeignFromAStream -> fromAStream(side, content) { foreign(listOf(it), whenGiven) }
            Storage.ReadOnlyFromAStream -> fromAStream(side, content) { readOnlyForeign(it, whenGiven) }
            Storage.ReadOnlyForeign -> {
                side.appended(content)
                calling { stream.append(readOnlyForeign(content, whenGiven)) }
            }
            Storage.Run -> {
                side.appended(content)
                calling { stream.append(byteSegmentsOfChunk(pool.acquire(content.size.bytes).filled(content))) }
            }
            Storage.Chain -> {
                side.appended(content, MODEL_CHUNK)
                calling { stream.append(chain(content)) }
            }
            Storage.SharedChain -> {
                side.appended(content, MODEL_CHUNK)
                val segments = chain(content)
                own(content, segments.share())
                calling { stream.append(segments) }
            }
            Storage.ChainTwice -> {
                val segments = chain(content)
                val again = segments.share()
                side.appended(content, MODEL_CHUNK)
                calling { stream.append(segments) }
                side.appended(content, MODEL_CHUNK)
                calling { stream.append(again) }
            }
            Storage.SplitRun -> {
                side.appended(content, third)
                val whole = byteSegmentsOfChunk(pool.acquire(content.size.bytes).filled(content))
                val split = segmentsBegin()
                for (from in content.indices step third) {
                    segmentsAppendShared(split, handleOf(whole), 0, from, minOf(third, content.size - from))
                }
                whole.close()
                calling { stream.append(byteSegmentsOf(split)) }
            }
            Storage.Foreign -> {
                side.appended(content, third)
                calling { stream.append(foreign(content.chunked(third), whenGiven)) }
            }
            Storage.ForeignAndEmpty -> {
                side.appended(content)
                calling { stream.append(foreign(listOf(emptyList(), content), whenGiven)) }
            }
        }
    }

    // ---- reading

    private fun assembled(content: List<Byte>): Long =
        (if (program.littleEndian) content.reversed() else content).fold(0L) { value, byte -> (value shl 8) or (byte.toLong() and 0xFF) }

    private fun <T> reads(
        what: String,
        expected: T,
        read: () -> T,
    ) {
        val got = calling(read)
        if (got is Answer.Got) same(what, expected, got.value)
    }

    private fun read(
        side: Side,
        kind: ReadKind,
        amount: Int,
    ) {
        val stream = side.stream
        val left = side.bytes.size
        when (kind) {
            ReadKind.Byte -> if (left >= 1) reads("readByte", side.take(1)[0]) { stream.readByte() }
            ReadKind.Short -> if (left >= 2) reads("readShort", assembled(side.take(2))) { stream.readShort().toLong() }
            ReadKind.Int -> if (left >= 4) reads("readInt", assembled(side.take(4))) { stream.readInt().toLong() }
            ReadKind.Long -> if (left >= 8) reads("readLong", assembled(side.take(8))) { stream.readLong() }
            ReadKind.Skip -> {
                side.take(amount)
                calling { stream.skip(amount) }
            }
            ReadKind.Segments -> {
                val content = side.take(amount)
                val got = calling { stream.readSegments(amount) }
                if (got is Answer.Got) own(content, got.value)
            }
            ReadKind.Buffer -> {
                val content = side.take(amount)
                val got = calling { stream.readBuffer(amount) }
                if (got is Answer.Got) own(content, got.value)
            }
        }
    }

    private fun peek(
        side: Side,
        kind: PeekKind,
        offset: Int,
        size: Int,
    ) {
        val stream = side.stream
        val bytes = side.bytes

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
            PeekKind.Length -> {
                val sum = expected(size).sumOf { it.toLong() and 0xFF }
                val length = if (holds(size)) FrameSize.declared(size, sum) else FrameSize.NeedsMoreData
                same("peekLength", length, SumOf(size).peekLength(stream, offset))
            }
            PeekKind.Mismatch -> {
                val pattern = bytes.take(size)
                if (pattern.isNotEmpty()) {
                    val buffer = BufferFactory.managed().allocate(pattern.size.bytes)
                    same("peekMismatch", -1, stream.peekMismatch(buffer.filled(pattern)))
                }
            }
        }
    }

    /** A length field of [width] bytes, whose value is their sum. */
    private class SumOf(
        private val width: Int,
    ) : BoundingLengthCodec<Int> {
        override val maxWireSize: ByteCount = width.bytes
        override val wireSize: WireSize = WireSize.exact(width.bytes)

        override fun decode(
            buffer: ReadBuffer,
            context: DecodeContext,
        ): Int = List(width) { buffer.readByte().toInt() and 0xFF }.sum()

        override fun applyBound(
            buffer: ReadBuffer,
            decodedValue: Int,
        ) = throw UnsupportedOperationException()

        override fun encode(
            buffer: WriteBuffer,
            value: Int,
            context: EncodeContext,
        ) = throw UnsupportedOperationException()
    }

    private fun own(
        content: List<Byte>,
        buffer: ReadBuffer,
    ) {
        same("a buffer's size", content.size, buffer.remaining())
        lookThrough("a buffer", content, buffer)
        owned += Owned(content, { List(content.size) { buffer[buffer.position() + it] } }, { buffer.freeIfNeeded() })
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

    private fun block(
        side: Side,
        step: Step.Block,
    ) {
        val amount = side.resolve(step.amount)
        if (step.kind != BlockKind.ScopedRead && amount == 0) return // no frame is empty, and no peek asks for nothing
        val content = if (step.kind == BlockKind.ScopedPeek) side.bytes.take(amount) else side.take(amount)
        val toThrow: Throwable = if (step.end == BlockEnd.Cancelled) CancellationException("cancelled") else Stopped()
        val result = Any()
        var ownThrow: PassedOn? = null
        val body: (ReadBuffer) -> Any = { view ->
            val block = OpenBlock(view, content)
            blocks += block
            check()
            try {
                runSteps(step.body, side)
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
                calling {
                    when (step.kind) {
                        BlockKind.ScopedRead -> side.stream.readBufferScoped(amount) { body(this) }
                        BlockKind.ScopedPeek -> side.stream.peekBufferScoped(0, amount) { body(this) }
                        BlockKind.Frame -> FrameOf(amount, body).readFrame(side.stream)
                    }
                }
            if (got is Answer.Got && got.value !== result) throw ModelMismatch("the read gave ${got.value}, not the block's result")
            if (got is Answer.Lost && ownThrow != null) throw ModelMismatch("a give-back's throw took the place of the block's")
        } catch (e: ModelMismatch) {
            throw e
        } catch (e: Throwable) {
            if (e !== ownThrow?.thrown) throw ModelMismatch("the read threw, not the block", e)
            if (step.end == BlockEnd.ThrowsThrough && blocks.size > outerBlocks) {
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
        for (side in sides) same("available()", side.bytes.size, side.stream.available())
        for (block in blocks) {
            val left = block.bytes.subList(block.read, block.bytes.size)
            same("bytes left for a block", left.size, block.view.remaining())
            same("a block", left, block.view.unread())
            lookThrough("a block", left, block.view)
            for ((slice, content) in block.slices) {
                same("a slice of a block", content, slice.unread())
                lookThrough("a slice of a block", content, slice)
            }
        }
        // Looked at once here and once when the program is over: a refusal is a throwable, the one thing here that costs time.
        while (endedSeen < ended.size) {
            val view = ended[endedSeen++]
            val (name, use) = useOfAnEndedView[look++ % useOfAnEndedView.size]
            if (!isRefused { use(view) }) throw ModelMismatch("$name of an ended block")
        }
        for (thing in owned) same("what the app holds", thing.bytes, thing.read())
        for (buffer in outside) if (buffer.given > 1) throw ModelMismatch("a buffer given back ${buffer.given} times")
    }

    /** One of the functions that go over memory in bulk, on [bytes], which reads [content]: what is around it is not looked at. */
    private fun lookThrough(
        what: String,
        content: List<Byte>,
        bytes: ReadBuffer,
    ) {
        val twin = BufferFactory.managed().allocate((content.size + 2 * AROUND).bytes, bytes.byteOrder)
        twin.fill(POISON)
        twin.position(AROUND)
        for (byte in content) twin.writeByte(byte)
        twin.setLimit(AROUND + content.size)
        twin.position(AROUND)
        val from = bytes.position()
        when (look++ % 7) {
            0 -> same("$what, contentEquals", true to true, bytes.contentEquals(twin) to twin.contentEquals(bytes))
            1 -> same("$what, mismatch", -1 to -1, bytes.mismatch(twin) to twin.mismatch(bytes))
            2 ->
                same(
                    "$what, indexOf",
                    content.indexOf(content.lastOrNull()) to -1,
                    bytes.indexOf(content.lastOrNull() ?: 0) to bytes.indexOf(POISON),
                )
            3 ->
                if (content.size >= 2) {
                    val last = twin.getShort(twin.limit() - 2)
                    same("$what, indexOf a short", twin.indexOf(last), bytes.indexOf(last))
                }
            4 -> same("$what, hashRange", twin.hashRange(AROUND, content.size), bytes.hashRange(from, content.size))
            5 -> same("$what, crc32", twin.crc32(AROUND, content.size), bytes.crc32(from, content.size))
            else -> {
                same("$what, readText", content.map { it.toInt().toChar() }.joinToString(""), bytes.readText(content.size))
                bytes.position(from)
            }
        }
        same("$what, the position after a look", from, bytes.position())
    }

    private fun ReadBuffer.unread(): List<Byte> = List(remaining()) { this[position() + it] }

    private fun isRefused(use: () -> Unit): Boolean =
        try {
            use()
            false
        } catch (_: IllegalStateException) {
            true
        } catch (_: BufferUnderflowException) {
            true // a slice of no bytes: its size is asked first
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
        do {
            val before = calls
            for (side in sides) {
                calling { side.stream.finish() }
                while (side.bytes.isNotEmpty()) reads("the rest of the stream", side.take(1)[0]) { side.stream.readByte() }
            }
            while (owned.isNotEmpty()) calling(owned.removeFirst().free)
            for (side in sides) side.release()
            check()
        } while (calls != before || !sides.all { it.isEmpty } || owned.isNotEmpty())
        same("buffers in the pool at the end, of those made", made, pool.stats().currentPoolSize)
        same("buffers of others given back", outside.size, outside.sumOf { it.given })
        same("deterministic buffers not freed", 0, deterministic.count { it is CloseableBuffer && !it.isFreed })
        same("segment handles still open", openHandles, openSegmentCount())
        if (!ended.all { isRefused { it[0] } }) throw ModelMismatch("bytes of an ended block, at the end")
        overwriteWhatIsFree()
        pool.trim()
    }

    private val useOfAnEndedView =
        listOf<Pair<String, (ReadBuffer) -> Unit>>(
            "readByte" to { it.readByte() },
            "indexOf" to { it.indexOf(1) },
            "indexOf a long" to { it.indexOf(1L) },
            "contentEquals" to { it.contentEquals(it) },
            "mismatch" to { it.mismatch(it) },
            "hashRange" to { it.hashRange(0, 1) },
            "crc32" to { it.crc32(0, 1) },
            "validateUtf8" to { it.validateUtf8(0, 1) },
            "readText" to { it.readText(1) },
            "xorMask" to { (it as? PlatformBuffer)?.xorMask(MASK) ?: it.readByte() },
            "fill" to { (it as? PlatformBuffer)?.fill(1) ?: it.readByte() },
        )

    private companion object {
        /** In front of a slice that starts behind bytes that are not the stream's. */
        const val FOREIGN: Byte = 0x7F

        /** Bytes on each side of the ones that a bulk function is to look at. */
        const val AROUND = 5
        const val MASK = 0x11223344
    }
}

/** What overwrites memory that was given back: no byte of a model's stream. */
private const val POISON: Byte = -1

private fun PlatformBuffer.poison() {
    resetForWrite()
    fill(POISON)
}
