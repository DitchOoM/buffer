package com.ditchoom.buffer.testkit

/**
 * How much of "who took this buffer" is kept for each allocation. The stack is taken when the buffer is allocated and read
 * only when a report is written, so a clean test pays for the capture and nothing else.
 */
public sealed interface Capture {
    /** Nothing is kept: no cost beyond the bookkeeping, and a report says [Origin.Unrecorded]. */
    public data object None : Capture

    /**
     * The default. One stack per allocation, taken when the buffer is allocated; a report shows the frames of the code that
     * allocated, without the kit's own and at most a dozen. A free that counts takes no stack; a misuse does.
     */
    public data object Site : Capture

    /** The whole allocation stack is shown, and each buffer's first free is recorded too, so a double free names both. */
    public data object Full : Capture
}

/** Where something happened. */
public sealed interface Origin {
    /** Not captured: [Capture.None], or a platform that gives no usable stack. */
    public data object Unrecorded : Origin

    /** The frames, innermost first, one line each. Never empty. */
    public class Stack internal constructor(
        public val frames: List<String>,
    ) : Origin {
        override fun toString(): String = frames.joinToString("\n") { "    at $it" }
    }
}

/** A captured place, kept as the stack it was taken from until a report needs its text. */
internal sealed interface Site {
    data object Nowhere : Site

    class Here(
        val trace: Throwable,
        val capture: Capture,
    ) : Site

    fun origin(): Origin =
        when (this) {
            Nowhere -> Origin.Unrecorded
            is Here -> {
                val lines =
                    trace
                        .stackTraceToString()
                        .lineSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .drop(1)
                        .map { it.removePrefix("at ") }
                        .dropWhile { line -> OWN_FRAMES.any { it in line } }
                        .toList()
                val shown = if (capture is Capture.Full) lines else lines.take(SITE_FRAMES)
                if (shown.isEmpty()) Origin.Unrecorded else Origin.Stack(shown)
            }
        }

    companion object {
        /** What a stack starts with when the kit took it: the capture, the tracked factory, the factory's own default-argument bridge. */
        private val OWN_FRAMES = listOf("Capture.kt", "TrackingBufferFactory.kt", "com.ditchoom.buffer.BufferFactory.")
        private const val SITE_FRAMES = 12

        fun here(capture: Capture): Site =
            when (capture) {
                Capture.None -> Nowhere
                Capture.Site, Capture.Full -> Here(Throwable(), capture)
            }

        /** A place that was recorded as a stack by someone else (strict mode's `OpenedHere`). */
        fun of(
            trace: Throwable,
            capture: Capture,
        ): Site = Here(trace, capture)
    }
}
