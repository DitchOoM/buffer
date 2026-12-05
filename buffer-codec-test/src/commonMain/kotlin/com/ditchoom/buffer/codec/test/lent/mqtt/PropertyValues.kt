package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import kotlin.jvm.JvmInline

/** An optional string property: [Absent], or [Present] with its text. Absent and empty differ on the wire. */
sealed interface TextProperty {
    // generator contract (@Tag Text)
    companion object {
        fun fromWire(text: String): TextProperty = Present(text)

        inline fun <R> fold(
            value: TextProperty,
            absent: () -> R,
            present: (String) -> R,
        ): R = if (value is Present) present(value.text) else absent()
    }

    object Absent : TextProperty {
        override fun toString(): String = "Absent"
    }

    class Present(
        val text: String,
    ) : TextProperty {
        override fun toString(): String = "Present($text)"
    }
}

/** An optional binary property: [Absent], or [Present] with bytes the codec never moves. */
sealed interface BinaryProperty {
    // generator contract (@Tag Binary)
    companion object {
        fun fromWire(bytes: ReadBuffer): BinaryProperty = Present(bytes)

        inline fun <R> fold(
            value: BinaryProperty,
            absent: () -> R,
            present: (ReadBuffer) -> R,
        ): R = if (value is Present) present(value.bytes) else absent()
    }

    object Absent : BinaryProperty {
        override fun toString(): String = "Absent"
    }

    class Present(
        val bytes: ReadBuffer,
    ) : BinaryProperty {
        override fun toString(): String = "Present(${bytes.remaining()} B)"
    }
}

/** Extended authentication (§4.12): none, or a method with optional data. Data without a method cannot be built. */
sealed interface Authentication {
    object None : Authentication {
        override fun toString(): String = "None"
    }

    class Method(
        val method: String,
        val data: BinaryProperty,
    ) : Authentication {
        override fun toString(): String = "Method($method, $data)"
    }
}

/** A seconds count (0 to 4,294,967,295) or [Absent]. What absence means is the field's (documented there). */
@JvmInline
value class Interval private constructor(
    @PublishedApi internal val raw: Long,
) {
    inline fun <R> fold(
        absent: () -> R,
        seconds: (Long) -> R,
    ): R = if (raw < 0) absent() else seconds(raw)

    override fun toString(): String = fold({ "Interval.Absent" }, { "Interval(${it}s)" })

    companion object {
        val Absent: Interval = Interval(-1)

        /** Throws [ValueOutOfRange] unless [seconds] is 0 to 4,294,967,295. */
        fun seconds(seconds: Long): Interval {
            if (seconds !in 0..0xFFFF_FFFFL) throw ValueOutOfRange(ValueOutOfRange.Field.Interval, seconds)
            return Interval(seconds)
        }

        internal fun wire(seconds: Long): Interval = Interval(seconds)

        // generator contract (@Tag U32)
        fun fromWire(raw: Long): Interval = Interval(raw)

        inline fun <R> fold(
            value: Interval,
            absent: () -> R,
            present: (Long) -> R,
        ): R = value.fold(absent, present)
    }
}

/** A Topic Alias (§3.3.2.3.4): [None] or 1 to 65535. */
@JvmInline
value class TopicAlias private constructor(
    @PublishedApi internal val raw: Int,
) {
    inline fun <R> fold(
        none: () -> R,
        alias: (Int) -> R,
    ): R = if (raw == 0) none() else alias(raw)

    override fun toString(): String = fold({ "TopicAlias.None" }, { "TopicAlias($it)" })

    companion object {
        val None: TopicAlias = TopicAlias(0)

        /** Throws [ValueOutOfRange] unless [alias] is 1 to 65535. */
        fun of(alias: Int): TopicAlias {
            if (alias !in 1..0xFFFF) throw ValueOutOfRange(ValueOutOfRange.Field.TopicAlias, alias.toLong())
            return TopicAlias(alias)
        }

        internal fun wire(alias: Int): TopicAlias = TopicAlias(alias)

        // generator contract (@Tag U16)
        val Absent: TopicAlias get() = None

        fun fromWire(raw: Int): TopicAlias = TopicAlias(raw)

        inline fun <R> fold(
            value: TopicAlias,
            absent: () -> R,
            present: (Int) -> R,
        ): R = value.fold(absent, present)
    }
}

/** A Subscription Identifier (§3.8.2.1.2): [None] or 1 to 268,435,455. */
@JvmInline
value class SubscriptionIdentifier private constructor(
    @PublishedApi internal val raw: Int,
) {
    inline fun <R> fold(
        none: () -> R,
        id: (Int) -> R,
    ): R = if (raw == 0) none() else id(raw)

    override fun toString(): String = fold({ "SubscriptionIdentifier.None" }, { "SubscriptionIdentifier($it)" })

    companion object {
        val None: SubscriptionIdentifier = SubscriptionIdentifier(0)

        /** Throws [ValueOutOfRange] unless [id] is 1 to 268,435,455. */
        fun of(id: Int): SubscriptionIdentifier {
            if (id !in 1..268_435_455) throw ValueOutOfRange(ValueOutOfRange.Field.SubscriptionIdentifier, id.toLong())
            return SubscriptionIdentifier(id)
        }

        internal fun wire(id: Int): SubscriptionIdentifier = SubscriptionIdentifier(id)
    }
}

/** Maximum Packet Size (§3.1.2.11.4): [Unlimited] (absent) or 1 to 4,294,967,295 bytes. */
@JvmInline
value class MaximumPacketSize private constructor(
    @PublishedApi internal val raw: Long,
) {
    inline fun <R> fold(
        unlimited: () -> R,
        bytes: (Long) -> R,
    ): R = if (raw == 0L) unlimited() else bytes(raw)

    override fun toString(): String = fold({ "MaximumPacketSize.Unlimited" }, { "MaximumPacketSize($it)" })

    companion object {
        val Unlimited: MaximumPacketSize = MaximumPacketSize(0)

        /** Throws [ValueOutOfRange] unless [bytes] is 1 to 4,294,967,295. */
        fun bytes(bytes: Long): MaximumPacketSize {
            if (bytes !in 1..0xFFFF_FFFFL) throw ValueOutOfRange(ValueOutOfRange.Field.MaximumPacketSize, bytes)
            return MaximumPacketSize(bytes)
        }

        internal fun wire(bytes: Long): MaximumPacketSize = MaximumPacketSize(bytes)
    }
}

/** Receive Maximum (§3.1.2.11.3): 1 to 65535; absence means 65535. */
@JvmInline
value class ReceiveMaximum private constructor(
    val value: Int,
) {
    override fun toString(): String = "ReceiveMaximum($value)"

    companion object {
        val Default: ReceiveMaximum = ReceiveMaximum(0xFFFF)

        /** Throws [ValueOutOfRange] unless [value] is 1 to 65535. */
        fun of(value: Int): ReceiveMaximum {
            if (value !in 1..0xFFFF) throw ValueOutOfRange(ValueOutOfRange.Field.ReceiveMaximum, value.toLong())
            return ReceiveMaximum(value)
        }

        internal fun wire(value: Int): ReceiveMaximum = ReceiveMaximum(value)
    }
}

/** Payload Format Indicator (§3.3.2.3.2). */
enum class PayloadFormat {
    Unspecified,
    Utf8,
    ;

    // generator contract (@Tag U8)
    companion object {
        val Absent: PayloadFormat get() = Unspecified

        fun fromWire(raw: Int): PayloadFormat = if (raw == 1) Utf8 else Unspecified

        fun accepts(raw: Int): Boolean = raw <= 1

        inline fun <R> fold(
            value: PayloadFormat,
            absent: () -> R,
            present: (Int) -> R,
        ): R = if (value == Utf8) present(1) else absent()
    }
}

/** A capability the server announces in CONNACK; absence means [Available]. */
enum class Availability { Available, NotAvailable }

/** Request Response Information (§3.1.2.11.6); absence means [NotRequested]. */
enum class ResponseInformationRequest { NotRequested, Requested }

/** Request Problem Information (§3.1.2.11.7); absence means [Requested]. */
enum class ProblemInformationRequest { Requested, NotRequested }

/** User Properties (§3.3.2.3.7): ordered name/value pairs, names may repeat. */
class UserProperties private constructor(
    private val names: Array<String>,
    private val values: Array<String>,
) {
    val size: Int get() = names.size

    fun name(index: Int): String = names[index]

    fun value(index: Int): String = values[index]

    /** A copy with one more pair at the end. */
    fun plus(
        name: String,
        value: String,
    ): UserProperties = UserProperties(arrayOf(*names, name), arrayOf(*values, value))

    override fun toString(): String =
        (0 until size).joinToString(prefix = "UserProperties(", postfix = ")") { "${names[it]}=${values[it]}" }

    companion object {
        val Empty: UserProperties = UserProperties(emptyArray(), emptyArray())

        fun of(
            name: String,
            value: String,
        ): UserProperties = Empty.plus(name, value)

        internal fun of(
            names: List<String>,
            values: List<String>,
        ): UserProperties = UserProperties(names.toTypedArray(), values.toTypedArray())

        // generator contract (@Tag TextPair @Repeated)
        fun fromWire(
            names: List<String>,
            values: List<String>,
        ): UserProperties = UserProperties(names.toTypedArray(), values.toTypedArray())
    }
}

/** Subscription Identifiers on a PUBLISH (§3.3.2.3.8): one per matching subscription. */
class SubscriptionIdentifiers private constructor(
    private val ids: IntArray,
) {
    val size: Int get() = ids.size

    operator fun get(index: Int): Int = ids[index]

    fun plus(id: SubscriptionIdentifier): SubscriptionIdentifiers = id.fold({ this }, { SubscriptionIdentifiers(ids + it) })

    override fun toString(): String = ids.joinToString(prefix = "SubscriptionIdentifiers(", postfix = ")")

    companion object {
        val Empty: SubscriptionIdentifiers = SubscriptionIdentifiers(IntArray(0))

        internal fun of(ids: IntArray): SubscriptionIdentifiers = SubscriptionIdentifiers(ids)

        // generator contract (@Tag Vbi @Repeated)
        fun fromWire(values: IntArray): SubscriptionIdentifiers = SubscriptionIdentifiers(values)
    }
}
