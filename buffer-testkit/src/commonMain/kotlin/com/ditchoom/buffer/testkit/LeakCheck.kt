@file:OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)

package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.OpenedHere
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.StrictBorrows
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.openSegmentsDetailOf
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration

/**
 * What a checked test left behind: buffers and `ByteSegments` still open ([leaked]), the ones the test said it keeps out on
 * purpose ([keptOut]), and what was done wrong ([misuse]).
 */
public class LeakReport internal constructor(
    public val leaked: List<OutRun>,
    public val keptOut: List<OutRun>,
    public val misuse: List<Misuse>,
) {
    public val isClean: Boolean get() = leaked.isEmpty() && misuse.isEmpty()

    public fun describe(): String =
        buildString {
            if (leaked.isNotEmpty()) append("${leaked.size} run(s) still out:\n").append(describeRuns(leaked)).append('\n')
            if (misuse.isNotEmpty()) append("${misuse.size} misuse(s):\n").append(describeMisuse(misuse)).append('\n')
            if (keptOut.isNotEmpty()) append("${keptOut.size} run(s) kept out on purpose:\n").append(describeRuns(keptOut)).append('\n')
        }
}

/** A checked test ended with buffers still out or misused. [report] names each, with where it was taken. */
public class LeakDetected internal constructor(
    public val report: LeakReport,
) : AssertionError("buffers leaked or misused:\n" + report.describe())

/** A leak check began while another one was running: borrowed-bytes strict mode is one per process. */
public class NestedLeakCheck internal constructor() : IllegalStateException()

/** [LeakScope.keepOut] was given a buffer the scope's factory did not make. */
public class NotTrackedHere internal constructor() : IllegalArgumentException()

/** The tracked factory of one checked test, and the way to say what stays out on purpose. */
public class LeakScope internal constructor(
    public val factory: TrackingBufferFactory,
    private val segmentsEpoch: Int,
) {
    private val keptSegments = AtomicReference<List<Pair<Long, String>>>(emptyList())

    /**
     * Says that [buffer] (and nothing else) stays open at the end of this test, and why. It is reported as kept out, never
     * as a leak, and never ignored: [LeakReport.keptOut] lists it.
     */
    public fun keepOut(
        buffer: PlatformBuffer,
        because: String,
    ) {
        val tracked = buffer as? TrackedBuffer ?: throw NotTrackedHere()
        if (tracked.run.tracker !== factory) throw NotTrackedHere()
        tracked.handle.stance.store(Stance.KeptOut(because))
    }

    /** As [keepOut], for `ByteSegments` the test keeps open. */
    public fun keepOut(
        segments: ByteSegments,
        because: String,
    ) {
        val handle = handleOf(segments)
        while (true) {
            val seen = keptSegments.load()
            if (keptSegments.compareAndSet(seen, seen + (handle to because))) return
        }
    }

    internal fun report(): LeakReport {
        val runs = factory.outstanding().runs + segmentRuns()
        val (kept, leaked) = runs.partition { it.isKeptOut }
        return LeakReport(leaked, kept, factory.misuse() + StrictBorrows.takeFailures().map { Misuse.ReleasedWhileInUse(it) })
    }

    private fun segmentRuns(): List<OutRun> {
        val kept = keptSegments.load().toMap()
        return openSegmentsDetailOf(segmentsEpoch).map { detail ->
            val stance = kept[detail.handle]?.let { Stance.KeptOut(it) } ?: Stance.Leaked
            OutRun(detail.pinnedBytes.bytes, listOf(OpenHandle(HandleKind.Segments, detail.site.origin(), stance)))
        }
    }

    private fun OpenedHere.origin(): Origin = Site.of(this, Capture.Site).origin()
}

/**
 * Runs [block] with a tracked factory over [factory] and fails with [LeakDetected] when it ends with a buffer still out, a
 * `ByteSegments` still open, or any misuse (freed twice, used after free, released while being read). Give the code under
 * test `scope.factory`.
 *
 * If [block] itself throws, that exception is the failure and the report is attached to it. Strict mode for borrowed bytes
 * is on for the block, so a `ByteSegments` or loop view released while a read of it is under way throws every time.
 * Not nested, and not for tests that run at once in one process.
 *
 * For owners that give buffers back from another thread, use [suspendLeakChecked].
 */
public fun <T> leakChecked(
    factory: BufferFactory = BufferFactory.Default,
    capture: Capture = Capture.Site,
    block: (LeakScope) -> T,
): T {
    val scope = begin(factory, capture)
    val outcome = runCatching { block(scope) }
    return finish(scope, outcome)
}

/**
 * [leakChecked] for a suspending [block] (it works inside `runTest`). After [block] returns it waits up to [settle], in real
 * time, for buffers that owners on other threads are still giving back, then checks.
 */
public suspend fun <T> suspendLeakChecked(
    factory: BufferFactory = BufferFactory.Default,
    capture: Capture = Capture.Site,
    settle: Duration = Duration.ZERO,
    block: suspend (LeakScope) -> T,
): T {
    val scope = begin(factory, capture)
    val outcome = runCatching { block(scope) }
    if (settle > Duration.ZERO) scope.factory.awaitReturned(settle)
    return finish(scope, outcome)
}

private fun begin(
    factory: BufferFactory,
    capture: Capture,
): LeakScope {
    if (StrictBorrows.enabled) throw NestedLeakCheck()
    StrictBorrows.takeFailures()
    val epoch = StrictBorrows.epoch + 1
    StrictBorrows.epoch = epoch
    StrictBorrows.enabled = true
    return LeakScope(factory.tracked(capture), epoch)
}

private fun <T> finish(
    scope: LeakScope,
    outcome: Result<T>,
): T {
    val report = scope.report()
    StrictBorrows.enabled = false
    val failure = outcome.exceptionOrNull()
    if (failure != null) {
        if (!report.isClean) failure.addSuppressed(LeakDetected(report))
        throw failure
    }
    if (!report.isClean) throw LeakDetected(report)
    return outcome.getOrThrow()
}
