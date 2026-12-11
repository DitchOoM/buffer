@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.text.readString
import com.ditchoom.buffer.text.writeString

/** What a UTF-8 string field must also satisfy beyond §1.5.4. */
enum class TextKind {
    /** Any well-formed string without U+0000. */
    Plain,

    /** A topic name (§4.7): no wildcards. Empty only where the caller allows it (an aliased v5 PUBLISH). */
    TopicName,

    /** A topic filter (§4.7.1): at least one byte, `+` and `#` only as whole levels, `#` last. */
    TopicFilter,
}

/**
 * MQTT's length-prefixed UTF-8 strings and binary data (§1.5.4, §1.5.6), read in place and
 * written size-first. Shared by the 3.1.1 and 5.0 codecs.
 */
object MqttText {
    const val MAX_BYTES: Int = 0xFFFF

    /**
     * Checks the [length] bytes at absolute [start] of [input] without allocating or moving its
     * position: well-formed UTF-8, no surrogate, no U+0000, and [kind]'s rules.
     *
     * @throws MqttDecodeException with [DecodeFailure.InvalidText].
     */
    fun validate(
        input: ReadBuffer,
        start: Int,
        length: Int,
        field: WireField,
        kind: TextKind,
    ) {
        val end = start + length
        var i = start
        while (i < end) {
            val b0 = input[i].toInt() and 0xFF
            if (b0 < 0x80) {
                if (b0 == 0) decodeFail(field, TextProblem.NullCharacter)
                i++
                continue
            }
            val need: Int
            var lo = 0x80
            var hi = 0xBF
            when (b0) {
                in 0xC2..0xDF -> need = 1
                0xE0 -> {
                    need = 2
                    lo = 0xA0
                }
                in 0xE1..0xEC, 0xEE, 0xEF -> need = 2
                0xED -> {
                    need = 2
                    hi = 0x9F
                }
                0xF0 -> {
                    need = 3
                    lo = 0x90
                }
                in 0xF1..0xF3 -> need = 3
                0xF4 -> {
                    need = 3
                    hi = 0x8F
                }
                else -> decodeFail(field, TextProblem.IllFormed)
            }
            if (i + need >= end) decodeFail(field, TextProblem.IllFormed)
            val b1 = input[i + 1].toInt() and 0xFF
            if (b1 < lo || b1 > hi) decodeFail(field, TextProblem.IllFormed)
            for (k in 2..need) {
                val bk = input[i + k].toInt() and 0xFF
                if (bk and 0xC0 != 0x80) decodeFail(field, TextProblem.IllFormed)
            }
            i += need + 1
        }
        when (kind) {
            TextKind.Plain -> Unit
            TextKind.TopicName -> {
                for (j in start until end) {
                    val c = input[j].toInt()
                    if (c == PLUS || c == HASH) decodeFail(field, TextProblem.WildcardInTopicName)
                }
            }
            TextKind.TopicFilter -> {
                if (length == 0) decodeFail(field, TextProblem.Empty)
                checkFilterBytes(input, start, end) { decodeFail(field, TextProblem.MisplacedWildcard) }
            }
        }
    }

    /** Reads the [length] bytes at absolute [start] as a string, leaving the position where it was. */
    fun read(
        input: ReadBuffer,
        start: Int,
        length: Int,
    ): String {
        if (length == 0) return ""
        val saved = input.position()
        input.position(start)
        try {
            return input.readString(length, Charset.UTF8)
        } finally {
            input.position(saved)
        }
    }

    /** An owned heap copy of the [length] bytes at absolute [start], positioned for reading. */
    fun copy(
        input: ReadBuffer,
        start: Int,
        length: Int,
    ): ReadBuffer {
        val copy = BufferFactory.managed().allocate(length.bytes)
        if (length > 0) {
            val savedPosition = input.position()
            val savedLimit = input.limit()
            input.position(start)
            input.setLimit(start + length)
            copy.write(input)
            input.setLimit(savedLimit)
            input.position(savedPosition)
        }
        copy.resetForRead()
        return copy
    }

    /**
     * The UTF-8 size of [text], without the two length bytes, after checking it can be sent:
     * no lone surrogate, no U+0000, [kind]'s rules, at most [MAX_BYTES].
     *
     * @throws MqttEncodeException
     */
    fun size(
        text: String,
        field: WireField,
        kind: TextKind,
    ): Int {
        var bytes = 0
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i].code
            when {
                c == 0 -> encodeFail(field, TextProblem.NullCharacter)
                c < 0x80 -> {
                    if (kind == TextKind.TopicName && (c == PLUS || c == HASH)) {
                        encodeFail(field, TextProblem.WildcardInTopicName)
                    }
                    bytes += 1
                }
                c < 0x800 -> bytes += 2
                c in 0xD800..0xDBFF -> {
                    if (i + 1 >= n || text[i + 1].code !in 0xDC00..0xDFFF) encodeFail(field, TextProblem.IllFormed)
                    bytes += 4
                    i++
                }
                c in 0xDC00..0xDFFF -> encodeFail(field, TextProblem.IllFormed)
                else -> bytes += 3
            }
            i++
        }
        if (kind == TextKind.TopicFilter) {
            if (n == 0) encodeFail(field, TextProblem.Empty)
            checkFilterChars(text) { encodeFail(field, TextProblem.MisplacedWildcard) }
        }
        if (bytes > MAX_BYTES) throw MqttEncodeException(EncodeRefusal.TextTooLong(field, bytes))
        return bytes
    }

    /** Writes [text] whose [size] came from [size]: two length bytes, then its UTF-8. */
    fun write(
        out: WriteBuffer,
        text: String,
        size: Int,
    ) {
        out.writeShort(size.toShort())
        if (size > 0) out.writeString(text, Charset.UTF8)
    }

    /** The size of binary [data] without its two length bytes; refuses more than [MAX_BYTES]. */
    fun binarySize(
        data: ReadBuffer,
        field: WireField,
    ): Int {
        val n = data.remaining()
        if (n > MAX_BYTES) throw MqttEncodeException(EncodeRefusal.BinaryTooLong(field, n))
        return n
    }

    /** Writes two length bytes and the remaining bytes of [data], leaving [data]'s position where it was. */
    fun writeBinary(
        out: WriteBuffer,
        data: ReadBuffer,
    ) {
        out.writeShort(data.remaining().toShort())
        writeBytes(out, data)
    }

    /** Writes the remaining bytes of [data], leaving its position where it was. */
    fun writeBytes(
        out: WriteBuffer,
        data: ReadBuffer,
    ) {
        val position = data.position()
        out.write(data)
        data.position(position)
    }

    private inline fun checkFilterBytes(
        input: ReadBuffer,
        start: Int,
        end: Int,
        fail: () -> Unit,
    ) {
        for (j in start until end) {
            val c = input[j].toInt()
            if (c == PLUS || c == HASH) {
                val levelStart = j == start || input[j - 1].toInt() == SLASH
                val levelEnd = j == end - 1 || input[j + 1].toInt() == SLASH
                if (!levelStart || !levelEnd || (c == HASH && j != end - 1)) fail()
            }
        }
    }

    private inline fun checkFilterChars(
        text: String,
        fail: () -> Unit,
    ) {
        val end = text.length
        for (j in 0 until end) {
            val c = text[j].code
            if (c == PLUS || c == HASH) {
                val levelStart = j == 0 || text[j - 1].code == SLASH
                val levelEnd = j == end - 1 || text[j + 1].code == SLASH
                if (!levelStart || !levelEnd || (c == HASH && j != end - 1)) fail()
            }
        }
    }

    private const val PLUS = '+'.code
    private const val HASH = '#'.code
    private const val SLASH = '/'.code

    private fun decodeFail(
        field: WireField,
        problem: TextProblem,
    ): Nothing = throw MqttDecodeException(DecodeFailure.InvalidText(field, problem))

    private fun encodeFail(
        field: WireField,
        problem: TextProblem,
    ): Nothing = throw MqttEncodeException(EncodeRefusal.InvalidText(field, problem))
}
