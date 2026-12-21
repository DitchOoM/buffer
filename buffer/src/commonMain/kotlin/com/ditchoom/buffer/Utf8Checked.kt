@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.jvm.JvmInline

/**
 * Proof that a run of bytes is well-formed UTF-8 ending on a character boundary: [byteCount] bytes were checked by this
 * library's validator. Only the validator makes one ([Utf8Checker], [Utf8Checked.of]); the constructor is internal, so no
 * caller can wrap bytes it never checked.
 *
 * [ReadBuffer.readText] with a proof decodes without validating again: there is nothing to reject and no U+FFFD to look for.
 * The proof is a fact about the bytes at the time of the check, so they must not change between the check and the decode.
 */
@JvmInline
value class Utf8Checked internal constructor(
    /** How many bytes the validator accepted: the length [ReadBuffer.readText] decodes. */
    val byteCount: Int,
) {
    companion object {
        /** The proof for no bytes: the empty text is well-formed, so this is a fact, not a claim. */
        val Empty: Utf8Checked = Utf8Checked(0)

        /**
         * Validates the absolute range `[offset, offset + length)` of [buffer] once (position untouched): [Utf8Check.Valid] with the
         * proof, [Utf8Check.Malformed] where the first ill-formed sequence starts, or [Utf8Check.Incomplete] where a character the end
         * cuts off starts. Use [Utf8Checker] where the text arrives in pieces.
         */
        fun of(
            buffer: ReadBuffer,
            offset: Int,
            length: Int,
        ): Utf8Check =
            when (val progress = Utf8Window.validate(buffer, offset, length)) {
                is Utf8Progress.Valid ->
                    if (progress.isBoundary) {
                        Utf8Check.Valid(Utf8Checked(length))
                    } else {
                        Utf8Check.Incomplete(length - progress.pendingBytes)
                    }
                is Utf8Progress.Malformed -> Utf8Check.Malformed(progress.at)
            }
    }
}

/** What a check of UTF-8 bytes came to: the proof, or why there is none. */
sealed interface Utf8Check {
    /** Well-formed and ending on a character boundary: [proof] is the only way to the unchecked decode. */
    class Valid(
        val proof: Utf8Checked,
    ) : Utf8Check

    /** An ill-formed sequence starts [at] bytes in (relative to the checked range; negative when it began in an earlier piece). */
    class Malformed(
        val at: Int,
    ) : Utf8Check

    /** Well-formed so far, but the text ends inside a character that starts [at] bytes in. */
    class Incomplete(
        val at: Int,
    ) : Utf8Check
}

/**
 * Resumable UTF-8 validation that hands out a [Utf8Checked] when the text ends on a character boundary. Feed each piece of a
 * message in order ([check]); a character split across pieces is carried in the state. Holds one shared state and a byte count:
 * no allocation per piece.
 */
class Utf8Checker {
    private var state: Utf8Progress.Valid = Utf8Progress.Valid.Start
    private var checked = 0L

    /** Whether no sequence is open: the text so far may end here. */
    val atBoundary: Boolean get() = state.isBoundary

    /** Bytes accepted since the last [reset]. */
    val checkedBytes: Long get() = checked

    /** Starts a new text. */
    fun reset() {
        state = Utf8Progress.Valid.Start
        checked = 0L
    }

    /**
     * Where the last rejected piece went wrong: the offset of the first ill-formed sequence, relative to that piece's first byte
     * (down to -3 when the sequence began in an earlier piece). Meaningful after [check] returned false.
     */
    var malformedAt: Int = 0
        private set

    /**
     * Checks the absolute range `[offset, offset + length)` of [buffer] as the next piece (position untouched). True: accepted and
     * counted. False: ill-formed, [malformedAt] says where, and the checker is unchanged.
     */
    fun check(
        buffer: ReadBuffer,
        offset: Int,
        length: Int,
    ): Boolean =
        when (val progress = Utf8Window.validate(buffer, offset, length, state)) {
            is Utf8Progress.Valid -> {
                state = progress
                checked += length
                true
            }
            is Utf8Progress.Malformed -> {
                malformedAt = progress.at
                false
            }
        }

    /**
     * What everything checked since [reset] comes to: [Utf8Check.Valid] with the proof when no character is open, otherwise
     * [Utf8Check.Incomplete] at the byte the open character starts. Allocates the result; [prove] does not.
     */
    fun proof(): Utf8Check = prove(onValid = { Utf8Check.Valid(it) }, onIncomplete = { Utf8Check.Incomplete(it) })

    /**
     * [proof] without the result object: [onValid] gets the proof, [onIncomplete] the offset of the open character. For a hot path
     * that makes one per message.
     */
    inline fun <R> prove(
        onValid: (Utf8Checked) -> R,
        onIncomplete: (Int) -> R,
    ): R {
        val open = openBytes()
        if (open != 0) return onIncomplete(offsetOfOpen(open))
        return onValid(provenBytes())
    }

    @PublishedApi
    internal fun openBytes(): Int = state.pendingBytes

    @PublishedApi
    internal fun offsetOfOpen(open: Int): Int = (checked - open).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    @PublishedApi
    internal fun provenBytes(): Utf8Checked {
        check(checked <= Int.MAX_VALUE) { "More than Int.MAX_VALUE bytes checked" }
        return Utf8Checked(checked.toInt())
    }
}

/**
 * Decodes the next [proof] bytes as UTF-8 and advances the position past them, without validating again. The same String
 * `readText(proof.byteCount, Utf8.Lenient)` returns for the same bytes, cheaper because the check already happened.
 *
 * @throws BufferUnderflowException if fewer bytes remain
 */
fun ReadBuffer.readText(proof: Utf8Checked): String {
    val length = proof.byteCount
    val start = position()
    if (remaining() < length) {
        throw BufferUnderflowException(
            "Buffer underflow: cannot read $length byte(s) at position $start (limit=${limit()}, remaining=${remaining()})",
        )
    }
    val text = decodeCheckedUtf8Platform(start, length) ?: readText(length, Utf8.Lenient)
    position(start + length)
    return text
}

/** The platform's decode of `[start, start + length)` with no validation, or null when this buffer has no faster path than `readText`. Position untouched. */
internal expect fun ReadBuffer.decodeCheckedUtf8Platform(
    start: Int,
    length: Int,
): String?

/** The stdlib's non-throwing decode over a managed array: one pass, no ill-formed-input handling because the proof says there is none. */
internal fun ReadBuffer.decodeCheckedUtf8Managed(
    start: Int,
    length: Int,
): String? {
    val managed = managedMemoryAccess ?: return null
    val offset = managed.arrayOffset + start
    return managed.backingArray.decodeToString(offset, offset + length)
}
