package com.ditchoom.buffer

import kotlin.random.Random

/** How the bytes of one append are stored. */
internal enum class Storage {
    /** A buffer of the pool, from its start. */
    PoolBuffer,

    /** A slice of a pool buffer, which starts behind bytes that are not the stream's. */
    PoolSlice,

    /** A buffer of the app's own class, whose memory ends when the stream frees it. */
    AppBuffer,

    /** A buffer of `BufferFactory.deterministic()`: its memory ends when it is freed. */
    Deterministic,

    /** What another stream gave out of the runs it held, behind a byte that was read already. */
    FromAStream,

    /** The same, of a run over somebody else's memory. */
    ForeignFromAStream,

    /** The same, of a run that is read-only, as a chunk of Apple's network is. */
    ReadOnlyFromAStream,

    /** One run over a pool buffer. */
    Run,

    /** The runs a chain seals, each as long as a pool buffer. */
    Chain,

    /** The runs of a chain, which the app holds a second handle on. */
    SharedChain,

    /** The same runs twice: one handle after the other, both in the stream. */
    ChainTwice,

    /** One buffer in three runs of one handle. */
    SplitRun,

    /** Runs over memory of somebody else's, which is told when each one is done. */
    Foreign,

    /** One such run that is read-only: what is cut from it is a `ReadBuffer` and nothing more. */
    ReadOnlyForeign,

    /** One such run, and a buffer of nothing that goes back when the last run was read. */
    ForeignAndEmpty,
}

/** A number of bytes, told so that a program stays valid when a part of it is left out. */
internal sealed interface Amount {
    data class Bytes(
        val n: Int,
    ) : Amount

    /** To the end of the piece [ahead] pieces on, and [more] bytes. */
    data class ToEdge(
        val ahead: Int,
        val more: Int,
    ) : Amount
}

/** What happens when memory that is not the pool's is given back. */
internal sealed interface GivenBack {
    data object Quietly : GivenBack

    /** Whoever gives it back gets a throwable. */
    data object Throws : GivenBack

    /** Its owner uses the stream it was appended to. */
    data class Calls(
        val steps: List<Step>,
    ) : GivenBack
}

/** What a stream does to the bytes on their way in. */
internal enum class Stage {
    None,

    /** Looks at them. */
    Observed,

    /** Copies them into pieces of its own size, and keeps the last one until it is full or the stream finishes. */
    Rechunked,

    /** Keeps what is appended until it has three of them or the stream finishes. */
    Withheld,
}

internal enum class ReadKind { Byte, Short, Int, Long, Buffer, Segments, Skip }

internal enum class PeekKind {
    Byte,
    Short,
    Int,
    Long,
    Buffer,
    Mismatch,

    /** A length field, by the default of `BoundingLengthCodec.peekLength`. */
    Length,
}

internal enum class BlockKind {
    ScopedRead,
    Frame,

    /** The bytes stay in the stream, so the block and what is read inside it see the same ones. */
    ScopedPeek,
}

/** How a block ends. */
internal enum class BlockEnd {
    Returns,

    /** It throws, and the code around the read catches it. */
    Throws,

    /** It throws, and the block around this one (when there is one) ends with the same throwable. */
    ThrowsThrough,
    Cancelled,
}

internal sealed interface Step {
    data class Append(
        val storage: Storage,
        val size: Int,
        val givenBack: GivenBack = GivenBack.Quietly,
    ) : Step

    data class Read(
        val kind: ReadKind,
        val amount: Amount,
    ) : Step

    data class Peek(
        val kind: PeekKind,
        val offset: Amount,
        val size: Int,
    ) : Step

    data class Block(
        val kind: BlockKind,
        val amount: Amount,
        val body: List<Step>,
        val end: BlockEnd,
    ) : Step

    /** The block [out] blocks further out reads [size] bytes of its own. */
    data class ReadLent(
        val out: Int,
        val size: Int,
    ) : Step

    /** The block [out] blocks further out keeps a slice of what is left of its bytes. */
    data class SliceLent(
        val out: Int,
    ) : Step

    /** The block [out] blocks further out masks its bytes in place and back, and fills them and writes them again. */
    data class RewriteLent(
        val out: Int,
    ) : Step

    /** [step] on the other of the two streams. */
    data class Elsewhere(
        val step: Step,
    ) : Step

    /** What is read as segments goes into the other stream. */
    data class Forward(
        val amount: Amount,
    ) : Step

    /** The app gives back the oldest thing it got from the stream. */
    data object FreeOldest : Step

    data object Finish : Step

    data object Release : Step
}

internal data class Program(
    val sharedPool: Boolean,
    val stage: Stage,
    val otherStage: Stage,
    val littleEndian: Boolean,
    val steps: List<Step>,
)

private const val DEEPEST = 3
private val SIZES = intArrayOf(1, 2, 7, 8, 31, 32, 33, MODEL_CHUNK - 1, MODEL_CHUNK, MODEL_CHUNK + 1, 2 * MODEL_CHUNK, 150)

/** The pool's buffer size in a model run. */
internal const val MODEL_CHUNK = 64

internal fun programOf(seed: Int): Program {
    val random = Random(seed)
    val appends = List(random.nextInt(1, 4)) { randomAppend(random) }
    return Program(
        random.nextBoolean(),
        randomStage(random),
        randomStage(random),
        random.nextInt(4) == 0,
        appends + randomSteps(random, 0, random.nextInt(2, 9)),
    )
}

private fun randomStage(random: Random) = if (random.nextInt(2) == 0) Stage.None else Stage.entries.random(random)

private fun randomSteps(
    random: Random,
    depth: Int,
    count: Int,
): List<Step> = List(count) { randomStep(random, depth) }

private fun randomStep(
    random: Random,
    depth: Int,
): Step {
    if (random.nextInt(6) == 0) return Step.Elsewhere(randomStep(random, depth))
    val pick = random.nextInt(106)
    return when {
        pick < 14 -> randomAppend(random)
        pick < 36 -> Step.Read(ReadKind.entries.random(random), randomAmount(random))
        pick < 48 -> Step.Peek(PeekKind.entries.random(random), randomAmount(random), SIZES.random(random))
        pick < 78 ->
            if (depth == DEEPEST) {
                Step.ReadLent(random.nextInt(depth), random.nextInt(1, 9))
            } else {
                val end = if (random.nextInt(3) == 0) BlockEnd.entries.random(random) else BlockEnd.Returns
                Step.Block(
                    BlockKind.entries.random(random),
                    randomAmount(random),
                    randomSteps(random, depth + 1, random.nextInt(0, 5)),
                    end,
                )
            }
        pick < 86 -> Step.ReadLent(random.nextInt(DEEPEST), random.nextInt(1, 9))
        pick < 91 -> Step.SliceLent(random.nextInt(DEEPEST))
        pick < 97 -> Step.FreeOldest
        pick < 100 -> Step.RewriteLent(random.nextInt(DEEPEST))
        pick < 103 -> Step.Forward(randomAmount(random))
        pick < 105 -> Step.Finish
        else -> Step.Release
    }
}

private fun randomAppend(random: Random) = Step.Append(Storage.entries.random(random), SIZES.random(random), randomGivenBack(random))

private fun randomGivenBack(random: Random): GivenBack =
    when (random.nextInt(8)) {
        0 -> GivenBack.Throws
        1 -> GivenBack.Calls(randomSteps(random, DEEPEST - 1, random.nextInt(1, 4)))
        else -> GivenBack.Quietly
    }

private fun randomAmount(random: Random): Amount =
    if (random.nextInt(3) == 0) {
        Amount.Bytes(random.nextInt(0, 40))
    } else {
        Amount.ToEdge(random.nextInt(3), random.nextInt(-1, 2))
    }

/** The smallest program that still fails, going from [failing] one simplification at a time. */
internal fun shrink(
    failing: Program,
    fails: (Program) -> Boolean,
): Program {
    var smallest = failing
    while (true) {
        smallest = simpler(smallest).firstOrNull(fails) ?: return smallest
    }
}

private fun simpler(program: Program): Sequence<Program> =
    sequence {
        if (program.sharedPool) yield(program.copy(sharedPool = false))
        if (program.stage != Stage.None) yield(program.copy(stage = Stage.None))
        if (program.otherStage != Stage.None) yield(program.copy(otherStage = Stage.None))
        if (program.littleEndian) yield(program.copy(littleEndian = false))
        yieldAll(simplerSteps(program.steps).map { program.copy(steps = it) })
    }

private fun simplerSteps(steps: List<Step>): Sequence<List<Step>> =
    sequence {
        for (i in steps.indices) {
            val before = steps.take(i)
            val after = steps.drop(i + 1)
            yield(before + after)
            val step = steps[i]
            if (step is Step.Block) yield(before + step.body + after)
            yieldAll(simplerStep(step).map { before + it + after })
        }
    }

private fun simplerStep(step: Step): Sequence<Step> =
    sequence {
        when (step) {
            is Step.Append -> {
                if (step.storage != Storage.PoolBuffer) yield(step.copy(storage = Storage.PoolBuffer))
                for (size in SIZES) if (size < step.size) yield(step.copy(size = size))
                if (step.givenBack != GivenBack.Quietly) yield(step.copy(givenBack = GivenBack.Quietly))
                if (step.givenBack is GivenBack.Calls) {
                    yieldAll(simplerSteps(step.givenBack.steps).map { step.copy(givenBack = GivenBack.Calls(it)) })
                }
            }
            is Step.Read -> {
                if (step.kind != ReadKind.Skip) yield(step.copy(kind = ReadKind.Skip))
                yieldAll(simplerAmount(step.amount).map { step.copy(amount = it) })
            }
            is Step.Peek -> {
                if (step.kind != PeekKind.Byte) yield(step.copy(kind = PeekKind.Byte))
                yieldAll(simplerAmount(step.offset).map { step.copy(offset = it) })
                if (step.size > 1) yield(step.copy(size = 1))
            }
            is Step.Block -> {
                if (step.kind != BlockKind.ScopedRead) yield(step.copy(kind = BlockKind.ScopedRead))
                if (step.end != BlockEnd.Returns) yield(step.copy(end = BlockEnd.Returns))
                if (step.end != BlockEnd.Returns && step.end != BlockEnd.Throws) yield(step.copy(end = BlockEnd.Throws))
                yieldAll(simplerAmount(step.amount).map { step.copy(amount = it) })
                yieldAll(simplerSteps(step.body).map { step.copy(body = it) })
            }
            is Step.ReadLent -> {
                if (step.out > 0) yield(step.copy(out = step.out - 1))
                if (step.size > 1) yield(step.copy(size = 1))
            }
            is Step.SliceLent -> if (step.out > 0) yield(step.copy(out = step.out - 1))
            is Step.RewriteLent -> if (step.out > 0) yield(step.copy(out = step.out - 1))
            is Step.Elsewhere -> {
                yield(step.step)
                yieldAll(simplerStep(step.step).map { Step.Elsewhere(it) })
            }
            is Step.Forward -> {
                yield(Step.Read(ReadKind.Segments, step.amount))
                yieldAll(simplerAmount(step.amount).map { step.copy(amount = it) })
            }
            Step.FreeOldest, Step.Finish, Step.Release -> Unit
        }
    }

private fun simplerAmount(amount: Amount): Sequence<Amount> =
    sequence {
        when (amount) {
            is Amount.Bytes ->
                if (amount.n >
                    1
                ) {
                    yieldAll(sequenceOf(Amount.Bytes(1), Amount.Bytes(amount.n / 2), Amount.Bytes(amount.n - 1)).distinct())
                }
            is Amount.ToEdge -> {
                if (amount.more != 0) yield(amount.copy(more = 0))
                if (amount.ahead > 0) yield(amount.copy(ahead = amount.ahead - 1))
            }
        }
    }
