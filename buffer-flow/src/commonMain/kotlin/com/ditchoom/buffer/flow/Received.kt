package com.ditchoom.buffer.flow

import kotlin.jvm.JvmInline

/**
 * What a typed receive saw: the answer its block computed from one decoded message, or how the stream
 * ended ([ReadResult.End.PeerFinished] or [ReadResult.End.PeerReset] with the peer's code). An end is a
 * value, never an exception.
 */
sealed interface Received<out R> {
    /** One message was decoded; [value] is what the receive's block returned for it. */
    @JvmInline
    value class Value<out R>(
        val value: R,
    ) : Received<R>
}
