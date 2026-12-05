@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer

/** Marks the reading helpers the version codecs share. Not for applications. */
@RequiresOptIn(level = RequiresOptIn.Level.ERROR)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class MqttCodecInternals

/**
 * Reads one packet body forward from absolute index [at] to [end] of [input], never moving the
 * buffer's position and never reading past [end]: a field that does not fit is
 * [DecodeFailure.LengthMismatch]. For packets decoded whole and seldom (CONNECT, SUBSCRIBE…);
 * the hot packets read their few bytes directly.
 */
@MqttCodecInternals
class BodyReader(
    val input: ReadBuffer,
    val type: PacketType,
    private val start: Int,
    val end: Int,
) {
    var at: Int = start
        private set

    val left: Int get() = end - at

    fun byte(field: WireField): Int {
        need(1, field)
        return input[at++].toInt() and 0xFF
    }

    fun short(field: WireField): Int {
        need(2, field)
        val v = ((input[at].toInt() and 0xFF) shl 8) or (input[at + 1].toInt() and 0xFF)
        at += 2
        return v
    }

    fun int(field: WireField): Long {
        need(4, field)
        var v = 0L
        for (k in 0 until 4) v = (v shl 8) or (input[at + k].toLong() and 0xFF)
        at += 4
        return v
    }

    fun vbi(field: WireField): Int {
        val read = VariableByteInteger.read(input, at, end, field)
        if (read < 0) mismatch(field, (-read).toInt())
        at += VariableByteInteger.lengthOf(read)
        return VariableByteInteger.valueOf(read)
    }

    /** A length-prefixed string, validated for [kind]. */
    fun text(
        field: WireField,
        kind: TextKind,
    ): String {
        val length = short(field)
        need(length, field)
        MqttText.validate(input, at, length, field, kind)
        val s = MqttText.read(input, at, length)
        at += length
        return s
    }

    /** Length-prefixed binary data, copied out of the lent bytes. */
    fun binary(field: WireField): ReadBuffer {
        val length = short(field)
        need(length, field)
        val copy = MqttText.copy(input, at, length)
        at += length
        return copy
    }

    /** Throws [DecodeFailure.LengthMismatch] unless every byte up to [end] was read. */
    fun expectEnd(field: WireField) {
        if (at != end) throw MqttDecodeException(DecodeFailure.LengthMismatch(type, field, end - start, at - start))
    }

    /** A reader for the next [length] bytes, which must fit; this one moves past them. */
    fun sub(
        length: Int,
        field: WireField,
    ): BodyReader {
        need(length, field)
        val sub = BodyReader(input, type, at, at + length)
        at += length
        return sub
    }

    private fun need(
        n: Int,
        field: WireField,
    ) {
        if (at + n > end) mismatch(field, n)
    }

    private fun mismatch(
        field: WireField,
        n: Int,
    ): Nothing = throw MqttDecodeException(DecodeFailure.LengthMismatch(type, field, end - start, at + n - start))
}

/** Runs [block] on [input] narrowed to [length] bytes at [offset] from its position, then restores position and limit. */
@MqttCodecInternals
inline fun <R> narrowed(
    input: ReadBuffer,
    offset: Int,
    length: Int,
    block: (ReadBuffer) -> R,
): R {
    val position = input.position()
    val limit = input.limit()
    input.position(position + offset)
    input.setLimit(position + offset + length)
    try {
        return block(input)
    } finally {
        input.setLimit(limit)
        input.position(position)
    }
}
