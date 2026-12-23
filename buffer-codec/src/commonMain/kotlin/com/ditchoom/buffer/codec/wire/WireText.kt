package com.ditchoom.buffer.codec.wire

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText
import kotlin.jvm.JvmInline

/** The verdict of [WireText.check]: [passed], or the [fault] found. One `Int`. */
@JvmInline
value class TextCheck
    @PublishedApi
    internal constructor(
        // -1: passed; otherwise a TextFault code
        @PublishedApi internal val code: Int,
    ) {
        val passed: Boolean get() = code < 0

        /** The problem, when not [passed]. */
        val fault: TextFault get() = TextFault(code)
    }

/** The verdict of [WireText.size]: the UTF-8 byte count, or the [fault] found. One `Long`. */
@JvmInline
value class TextSize
    @PublishedApi
    internal constructor(
        // >= 0: bytes; otherwise -(TextFault code + 1)
        @PublishedApi internal val bits: Long,
    ) {
        val passed: Boolean get() = bits >= 0

        val bytes: Int get() = bits.toInt()

        val fault: TextFault get() = TextFault((-bits - 1).toInt())
    }

/**
 * UTF-8 text fields read in place and written size-first. A forbidden set is a mask of ASCII
 * characters below 64: bit `c` set refuses character `c`.
 */
object WireText {
    private val PASSED = TextCheck(-1)

    /**
     * Checks the [length] bytes at absolute [start] of [input] without allocating or moving its
     * position: well-formed UTF-8 without surrogates and no character of [encodingForbids] (the
     * first problem in byte order), then no character of [forbids].
     */
    fun check(
        input: ReadBuffer,
        start: Int,
        length: Int,
        encodingForbids: Long,
        forbids: Long,
    ): TextCheck {
        val end = start + length
        var i = start
        while (i < end) {
            val b0 = input[i].toInt() and 0xFF
            if (b0 < 0x80) {
                if (b0 < 64 && (encodingForbids ushr b0) and 1L != 0L) return TextCheck(TextFault.forbidden(b0).code)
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
                else -> return TextCheck(TextFault.IllFormed.code)
            }
            if (end - i <= need) return TextCheck(TextFault.IllFormed.code)
            val b1 = input[i + 1].toInt() and 0xFF
            if (b1 < lo || b1 > hi) return TextCheck(TextFault.IllFormed.code)
            for (k in 2..need) {
                if (input[i + k].toInt() and 0xC0 != 0x80) return TextCheck(TextFault.IllFormed.code)
            }
            i += need + 1
        }
        if (forbids != 0L) {
            for (j in start until end) {
                val c = input[j].toInt()
                if (c in 0..63 && (forbids ushr c) and 1L != 0L) return TextCheck(TextFault.forbidden(c).code)
            }
        }
        return PASSED
    }

    /**
     * Whether [text] is ASCII with no character of [forbids]: then its UTF-8 size is its length.
     * The common case of [size], with no branch per character.
     */
    fun isPlain(
        text: String,
        forbids: Long,
    ): Boolean = plainText(text, forbids)

    /**
     * The UTF-8 size of [text] after checking it can be sent: no lone surrogate and no character of
     * [encodingForbids] or [forbids], the first problem in character order.
     */
    fun size(
        text: String,
        encodingForbids: Long,
        forbids: Long,
    ): TextSize {
        val mask = encodingForbids or forbids
        var bytes = 0L
        var i = 0
        val n = text.length
        while (i < n) {
            val c = text[i].code
            when {
                c < 0x80 -> {
                    if (c < 64 && (mask ushr c) and 1L != 0L) return TextSize(-(TextFault.forbidden(c).code + 1L))
                    bytes += 1
                }
                c < 0x800 -> bytes += 2
                c in 0xD800..0xDBFF -> {
                    if (i >= n - 1 || text[i + 1].code !in 0xDC00..0xDFFF) return TextSize(-1)
                    bytes += 4
                    i++
                }
                c in 0xDC00..0xDFFF -> return TextSize(-1)
                else -> bytes += 3
            }
            i++
        }
        return TextSize(bytes)
    }

    /** The [length] bytes at absolute [start] as a string; the position is left where it was. */
    fun read(
        input: ReadBuffer,
        start: Int,
        length: Int,
    ): String {
        if (length == 0) return ""
        val saved = input.position()
        input.position(start)
        try {
            return input.readText(length)
        } finally {
            input.position(saved)
        }
    }

    /** Writes [text], whose UTF-8 [size] came from [size]. */
    fun write(
        out: WriteBuffer,
        text: String,
        size: Int,
    ) {
        if (size > 0) out.writeText(text)
    }

    /** An owned heap copy of the [length] bytes at absolute [start], positioned for reading. */
    fun copy(
        input: ReadBuffer,
        start: Int,
        length: Int,
    ): ReadBuffer {
        checkLent(input.limit(), start, length)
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

    /** Writes the remaining bytes of [data], leaving its position where it was. */
    fun writeBytes(
        out: WriteBuffer,
        data: ReadBuffer,
    ) {
        val position = data.position()
        out.write(data)
        data.position(position)
    }
}
