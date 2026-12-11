package com.ditchoom.buffer.codec.wire

import com.ditchoom.buffer.ByteCount
import kotlin.jvm.JvmInline

/** What is wrong with a text field: not well-formed UTF-8 (or a surrogate), or a forbidden character. */
@JvmInline
value class TextFault
    @PublishedApi
    internal constructor(
        // 0: ill-formed; otherwise 1 + the forbidden character
        @PublishedApi internal val code: Int,
    ) {
        inline fun <R> fold(
            illFormed: () -> R,
            forbidden: (Char) -> R,
        ): R = if (code == 0) illFormed() else forbidden((code - 1).toChar())

        override fun toString(): String = fold({ "TextFault.IllFormed" }, { "TextFault.Forbidden(${it.code})" })

        companion object {
            val IllFormed: TextFault = TextFault(0)

            fun forbidden(c: Int): TextFault = TextFault(c + 1)
        }
    }

/**
 * Why generated decode refused the bytes. Generated code calls an `object` implementing this
 * statically, with the root's message enum [M] and field enum [F]; every method throws. The
 * defaults throw [WireDecodeException] with a [WireFailure].
 */
interface DecodeFailures<M : Any, F : Any> {
    /** The first byte's type nibble names no packet of the root. */
    fun reservedType(type: Int): Nothing = throw WireDecodeException(WireFailure.ReservedType(type))

    /** The low nibble is not one [message] may carry. */
    fun invalidFlags(
        message: M,
        flags: Int,
    ): Nothing = throw WireDecodeException(WireFailure.InvalidFlags(message, flags))

    /** A variable byte integer runs past four bytes or is longer than needed. */
    fun invalidVarint(field: F): Nothing = throw WireDecodeException(WireFailure.InvalidVarint(field))

    /** [message] declares [totalBytes], past the [limit] the receiver set. Refused from the header. */
    fun tooLarge(
        message: M,
        totalBytes: ByteCount,
        limit: ByteCount,
    ): Nothing = throw WireDecodeException(WireFailure.TooLarge(message, totalBytes, limit))

    /** The input holds [available] bytes of a [needed]-byte frame: the caller decoded before `peek` said ready. */
    fun incompleteFrame(
        message: M,
        needed: Int,
        available: Int,
    ): Nothing = throw WireDecodeException(WireFailure.IncompleteFrame(message, needed, available))

    /** The fields need [consumed] bytes, but the length that bounds them says [declared]. */
    fun lengthMismatch(
        message: M,
        field: F,
        declared: Int,
        consumed: Int,
    ): Nothing = throw WireDecodeException(WireFailure.LengthMismatch(message, field, declared, consumed))

    fun invalidText(
        field: F,
        fault: TextFault,
    ): Nothing = throw WireDecodeException(WireFailure.InvalidText(field, fault))

    /** A [NonZero] field is zero. */
    fun zeroNotAllowed(
        message: M,
        field: F,
    ): Nothing = throw WireDecodeException(WireFailure.ZeroNotAllowed(message, field))

    /** A tag no block of the root defines. */
    fun unknownTag(tag: Int): Nothing = throw WireDecodeException(WireFailure.UnknownTag(tag))

    /** A tag the root defines but this block does not hold. */
    fun tagNotAllowed(
        message: M,
        tag: Int,
    ): Nothing = throw WireDecodeException(WireFailure.TagNotAllowed(message, tag))

    /** A tag without [Repeated] appears again. */
    fun duplicateTag(tag: Int): Nothing = throw WireDecodeException(WireFailure.DuplicateTag(tag))

    /**
     * A lent head of [message] was read against bytes it was not read from: the head stamped the
     * input's [stamped] generation (its low bits), the input now has [current]. Its chunk went back to
     * the pool, or the input is another buffer.
     */
    fun staleHead(
        message: M,
        stamped: Int,
        current: Int,
    ): Nothing = throw WireDecodeException(WireFailure.StaleHead(message, stamped, current))

    /** A scalar whose type's contract does not accept [value] (its `accepts`). */
    fun invalidValue(
        message: M,
        field: F,
        value: Int,
    ): Nothing = throw WireDecodeException(WireFailure.InvalidValue(message, field, value))

    /** A tag value its type does not accept, or a zero for a [NonZero] tag. */
    fun invalidTagValue(
        tag: Int,
        value: Long,
    ): Nothing = throw WireDecodeException(WireFailure.InvalidTagValue(tag, value))
}

/** Why generated encode refused a value. Nothing was written. Defaults throw [WireEncodeException]. */
interface EncodeFailures<M : Any, F : Any> {
    /** The buffer has [remaining] bytes of room and the frame needs [needed]. */
    fun noRoom(
        needed: Int,
        remaining: Int,
    ): Nothing = throw WireEncodeException(WireRefusal.NoRoom(needed, remaining))

    /** The body would be [remainingLength] bytes, more than the frame carries. */
    fun tooLarge(
        message: M,
        remainingLength: Long,
    ): Nothing = throw WireEncodeException(WireRefusal.TooLarge(message, remainingLength))

    fun invalidText(
        field: F,
        fault: TextFault,
    ): Nothing = throw WireEncodeException(WireRefusal.InvalidText(field, fault))

    /** Text of [bytes] UTF-8 bytes does not fit its length prefix. */
    fun textTooLong(
        field: F,
        bytes: ByteCount,
    ): Nothing = throw WireEncodeException(WireRefusal.TextTooLong(field, bytes))

    /** Binary data of [bytes] does not fit its length prefix. */
    fun bytesTooLong(
        field: F,
        bytes: ByteCount,
    ): Nothing = throw WireEncodeException(WireRefusal.BytesTooLong(field, bytes))

    /** A `@When` field is present while its predicate is false, or absent while it is true. */
    fun conditionMismatch(field: F): Nothing = throw WireEncodeException(WireRefusal.ConditionMismatch(field))

    /** A [NonZero] list of [message] is empty. */
    fun zeroNotAllowed(
        message: M,
        field: F,
    ): Nothing = throw WireEncodeException(WireRefusal.ZeroNotAllowed(message, field))
}

/** The default decode failures: numbers and enums only. */
sealed interface WireFailure {
    class ReservedType(
        val type: Int,
    ) : WireFailure {
        override fun toString(): String = "ReservedType($type)"
    }

    class InvalidFlags(
        val message: Any,
        val flags: Int,
    ) : WireFailure {
        override fun toString(): String = "InvalidFlags($message, $flags)"
    }

    class InvalidVarint(
        val field: Any,
    ) : WireFailure {
        override fun toString(): String = "InvalidVarint($field)"
    }

    class TooLarge(
        val message: Any,
        val totalBytes: ByteCount,
        val limit: ByteCount,
    ) : WireFailure {
        override fun toString(): String = "TooLarge($message, ${totalBytes.inWholeBytes} > ${limit.inWholeBytes})"
    }

    class IncompleteFrame(
        val message: Any,
        val needed: Int,
        val available: Int,
    ) : WireFailure {
        override fun toString(): String = "IncompleteFrame($message, needed=$needed, available=$available)"
    }

    class LengthMismatch(
        val message: Any,
        val field: Any,
        val declared: Int,
        val consumed: Int,
    ) : WireFailure {
        override fun toString(): String = "LengthMismatch($message, $field, declared=$declared, consumed=$consumed)"
    }

    class InvalidText(
        val field: Any,
        val fault: TextFault,
    ) : WireFailure {
        override fun toString(): String = "InvalidText($field, $fault)"
    }

    class ZeroNotAllowed(
        val message: Any,
        val field: Any,
    ) : WireFailure {
        override fun toString(): String = "ZeroNotAllowed($message, $field)"
    }

    class UnknownTag(
        val tag: Int,
    ) : WireFailure {
        override fun toString(): String = "UnknownTag($tag)"
    }

    class TagNotAllowed(
        val message: Any,
        val tag: Int,
    ) : WireFailure {
        override fun toString(): String = "TagNotAllowed($message, $tag)"
    }

    class DuplicateTag(
        val tag: Int,
    ) : WireFailure {
        override fun toString(): String = "DuplicateTag($tag)"
    }

    class InvalidValue(
        val message: Any,
        val field: Any,
        val value: Int,
    ) : WireFailure {
        override fun toString(): String = "InvalidValue($message, $field, $value)"
    }

    class InvalidTagValue(
        val tag: Int,
        val value: Long,
    ) : WireFailure {
        override fun toString(): String = "InvalidTagValue($tag, $value)"
    }

    class StaleHead(
        val message: Any,
        val stamped: Int,
        val current: Int,
    ) : WireFailure {
        override fun toString(): String = "StaleHead($message, stamped=$stamped, current=$current)"
    }
}

/** The default encode refusals. */
sealed interface WireRefusal {
    class NoRoom(
        val needed: Int,
        val remaining: Int,
    ) : WireRefusal {
        override fun toString(): String = "NoRoom(needed=$needed, remaining=$remaining)"
    }

    class TooLarge(
        val message: Any,
        val remainingLength: Long,
    ) : WireRefusal {
        override fun toString(): String = "TooLarge($message, $remainingLength)"
    }

    class InvalidText(
        val field: Any,
        val fault: TextFault,
    ) : WireRefusal {
        override fun toString(): String = "InvalidText($field, $fault)"
    }

    class TextTooLong(
        val field: Any,
        val bytes: ByteCount,
    ) : WireRefusal {
        override fun toString(): String = "TextTooLong($field, ${bytes.inWholeBytes})"
    }

    class BytesTooLong(
        val field: Any,
        val bytes: ByteCount,
    ) : WireRefusal {
        override fun toString(): String = "BytesTooLong($field, ${bytes.inWholeBytes})"
    }

    class ConditionMismatch(
        val field: Any,
    ) : WireRefusal {
        override fun toString(): String = "ConditionMismatch($field)"
    }

    class ZeroNotAllowed(
        val message: Any,
        val field: Any,
    ) : WireRefusal {
        override fun toString(): String = "ZeroNotAllowed($message, $field)"
    }
}

/** Received bytes are not acceptable; [failure] says why. */
class WireDecodeException(
    val failure: WireFailure,
) : RuntimeException() {
    override val message: String
        get() = failure.toString()
}

/** A value cannot be encoded; [refusal] says why. Nothing was written. */
class WireEncodeException(
    val refusal: WireRefusal,
) : IllegalArgumentException() {
    override val message: String
        get() = refusal.toString()
}
