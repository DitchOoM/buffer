package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.bytes

/** What kind of handle on a run is still open. */
public enum class HandleKind {
    /** The buffer the factory handed out. */
    Owner,

    /** A slice of a pooled buffer, which holds a reference of its own until it is freed. */
    Slice,

    /** A `ByteSegments` value, which is closed or given away. */
    Segments,
}

/** Whether a test said an open handle is meant to be open. */
public sealed interface Stance {
    /** Nobody said so: it is a leak. */
    public data object Leaked : Stance

    /** The test kept it out on purpose, and said why ([LeakScope.keepOut]). */
    public class KeptOut internal constructor(
        public val because: String,
    ) : Stance
}

/** One handle that is still open: what it is, where it was taken, and whether the test accepted it. */
public class OpenHandle internal constructor(
    public val kind: HandleKind,
    public val origin: Origin,
    public val stance: Stance,
) {
    override fun toString(): String = "$kind handle" + (stance as? Stance.KeptOut)?.let { " (kept out: ${it.because})" }.orEmpty()
}

/**
 * A run of memory that is out: it goes back only when every handle in [handles] is closed, so a buffer whose owner freed it
 * is still listed while a slice of it is open. [capacity] is what the run pins; for `ByteSegments` it is the capacity of
 * their runs split over the values that share them, so shared runs add up once.
 */
public class OutRun internal constructor(
    public val capacity: ByteCount,
    public val handles: List<OpenHandle>,
) {
    /** True when every open handle on this run was kept out on purpose. */
    public val isKeptOut: Boolean get() = handles.all { it.stance is Stance.KeptOut }
}

/** What is out right now. */
public class Outstanding internal constructor(
    public val runs: List<OutRun>,
) {
    /** Handles open, across all runs. */
    public val handleCount: Int get() = runs.sumOf { it.handles.size }

    /** What the runs pin. */
    public val bytes: ByteCount get() = runs.sumOf { it.capacity.inWholeBytes }.bytes

    public val isEmpty: Boolean get() = runs.isEmpty()

    public fun describe(): String = describeRuns(runs)
}

/** What was done wrong with a buffer, as opposed to left open. */
public sealed interface Misuse {
    /** Where the misuse happened. */
    public val at: Origin

    /** Where the buffer was allocated. */
    public val allocatedAt: Origin

    /** The buffer was freed twice; [firstFreeAt] is the free that counted. */
    public class DoubleFree internal constructor(
        public val capacity: ByteCount,
        override val allocatedAt: Origin,
        public val firstFreeAt: Origin,
        override val at: Origin,
    ) : Misuse

    /** A freed buffer was asked for [use]. Reads and writes of a freed buffer are caught by the platform (pooled, native and linear-memory buffers throw). */
    public class UseAfterFree internal constructor(
        public val use: Use,
        public val capacity: ByteCount,
        override val allocatedAt: Origin,
        override val at: Origin,
    ) : Misuse

    /** A buffer was handed to the factory that did not make it, and not freed. */
    public class ForeignFree internal constructor(
        public val capacity: ByteCount,
        override val at: Origin,
    ) : Misuse {
        override val allocatedAt: Origin get() = Origin.Unrecorded
    }

    /** Strict mode: a `ByteSegments` or loop view was released while a read of it was under way. */
    public class ReleasedWhileInUse internal constructor(
        public val failure: Throwable,
    ) : Misuse {
        override val at: Origin get() = Origin.Unrecorded
        override val allocatedAt: Origin get() = Origin.Unrecorded
    }
}

/** What a freed buffer was asked to do. */
public enum class Use { Slice, Unwrap }

/** The answer of [TrackingBufferFactory.free]. */
public sealed interface FreeResult {
    public data object Freed : FreeResult

    /** The buffer is not from this factory: nothing was freed, and a [Misuse.ForeignFree] was recorded. */
    public data object NotMine : FreeResult
}

internal fun describeRuns(runs: List<OutRun>): String =
    runs.joinToString("\n") { run ->
        buildString {
            append("  ${run.capacity} out, ${run.handles.size} handle(s) open")
            for (handle in run.handles) {
                append("\n    - $handle, taken at:")
                append("\n").append(handle.origin.toString().prependIndent("    "))
            }
        }
    }

internal fun describeMisuse(misuse: List<Misuse>): String =
    misuse.joinToString("\n") { m ->
        when (m) {
            is Misuse.DoubleFree ->
                "  freed twice (${m.capacity}); allocated at:\n${m.allocatedAt}\n" +
                    "  first freed at:\n${m.firstFreeAt}\n  freed again at:\n${m.at}"
            is Misuse.UseAfterFree -> "  ${m.use} after free (${m.capacity}); allocated at:\n${m.allocatedAt}\n  used at:\n${m.at}"
            is Misuse.ForeignFree -> "  freed by a factory that did not make it (${m.capacity}), at:\n${m.at}"
            is Misuse.ReleasedWhileInUse -> "  ${m.failure.message}"
        }
    }
