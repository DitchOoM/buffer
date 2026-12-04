package com.ditchoom.buffer.flow

import com.ditchoom.buffer.ReadBuffer
import kotlin.jvm.JvmInline

/**
 * Result of a byte-level read: the bytes read, or how the receive side ended.
 *
 * Every arm is a value, the reset's code included, so no layer that passes a [ReadResult] on can drop
 * what the transport knew.
 */
sealed interface ReadResult {
    /** Bytes were read. Ownership of [buffer] passes to the caller. */
    @JvmInline
    value class Data(
        val buffer: ReadBuffer,
    ) : ReadResult

    /** The receive side is over: nothing more will arrive. A typed receive answers the same values. */
    sealed interface End :
        ReadResult,
        Received<Nothing> {
        /** The peer finished cleanly: a FIN, a TCP close. */
        data object PeerFinished : End

        /**
         * The peer aborted the stream. [code] is the reason it sent, or [ResetCode.None] when the
         * transport carries none (a TCP RST).
         */
        data class PeerReset(
            val code: ResetCode,
        ) : End
    }
}

/**
 * The application code a peer's reset carried, when the transport has one (QUIC's RESET_STREAM does,
 * a TCP RST does not).
 */
sealed interface ResetCode {
    /** The transport's reset carries no code. */
    data object None : ResetCode

    /** The peer's application error code. */
    @JvmInline
    value class Code(
        val value: Long,
    ) : ResetCode
}

/** Result of a write operation — number of bytes written. */
@JvmInline
value class BytesWritten(
    val count: Int,
)
