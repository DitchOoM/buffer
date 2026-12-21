package com.ditchoom.buffer.codec.processor

/**
 * PROTOTYPE, internal. What a generated packed value class could look like: declare the parts,
 * get a `@JvmInline value class` over one `Int` or `Long`, an accessor per part, a constructor
 * that takes the parts, and its codec. The public way to declare the parts is the owner's
 * decision; nothing here is reachable from an annotation.
 *
 * Layout rules, chosen so the packed value and the wire agree and nothing is ambiguous:
 * - The first part declared sits in the HIGHEST bits. A big-endian write of the packed value is
 *   then the parts in declaration order, the same bytes a `data class` with the same fields
 *   would write whenever every width is a whole number of bytes.
 * - The widths add up to exactly 8, 16, 32 or 64. No padding is implied; a gap is written as an
 *   explicit part, so the width is never a guess.
 * - Storage is `Int` up to 32 bits (8 and 16 keep the value non-negative) and `Long` for 64.
 * - A part's value is range-checked in the constructor, never silently masked.
 */
internal sealed interface PackedPart {
    val name: String
    val bits: Int

    /** An IEEE 754 single, 32 bits, stored by its raw bits (NaN payloads survive). */
    data class Float32(
        override val name: String,
    ) : PackedPart {
        override val bits: Int get() = 32
    }

    /** An integer of [bits] bits, exposed as `Int`. Unsigned: 0 until 2^bits. Signed: two's complement. */
    data class IntBits(
        override val name: String,
        override val bits: Int,
        val signed: Boolean,
    ) : PackedPart {
        init {
            require(bits in 1..32) { "`$name`: an integer part is 1 to 32 bits wide, not $bits" }
            require(signed || bits < 32) { "`$name`: an unsigned 32-bit part does not fit an Int; declare it signed" }
        }
    }

    /** One bit, exposed as `Boolean`. */
    data class Flag(
        override val name: String,
    ) : PackedPart {
        override val bits: Int get() = 1
    }
}

internal class PackedLayout(
    val packageName: String,
    val name: String,
    val parts: List<PackedPart>,
) {
    val totalBits: Int = parts.sumOf { it.bits }

    init {
        require(parts.isNotEmpty()) { "$name has no parts" }
        require(totalBits in WIDTHS) { "$name parts add up to $totalBits bits; they must add up to 8, 16, 32 or 64" }
        val duplicate = parts.groupBy { it.name }.entries.firstOrNull { it.value.size > 1 }
        require(duplicate == null) { "$name declares `${duplicate?.key}` twice" }
    }

    private val isLong: Boolean get() = totalBits == 64

    /** Bit position of the lowest bit of [part]. */
    fun shiftOf(part: PackedPart): Int = totalBits - parts.takeWhile { it !== part }.sumOf { it.bits } - part.bits

    fun render(): String {
        val storage = if (isLong) "Long" else "Int"
        val fullMask = mask(totalBits)
        val sb = StringBuilder()
        sb.appendLine("package $packageName")
        sb.appendLine()
        sb.appendLine("import com.ditchoom.buffer.ByteCount")
        sb.appendLine("import com.ditchoom.buffer.ReadBuffer")
        sb.appendLine("import com.ditchoom.buffer.WriteBuffer")
        sb.appendLine("import com.ditchoom.buffer.codec.Codec")
        sb.appendLine("import com.ditchoom.buffer.codec.DecodeContext")
        sb.appendLine("import com.ditchoom.buffer.codec.EncodeContext")
        sb.appendLine("import com.ditchoom.buffer.codec.WireSize")
        sb.appendLine("import kotlin.jvm.JvmInline")
        sb.appendLine()
        sb.appendLine("/** $totalBits bits on the wire, big-endian: ${parts.joinToString(", ") { "${it.name} (${it.bits})" }}. */")
        sb.appendLine("@JvmInline")
        sb.appendLine("value class $name(val packed: $storage) {")
        sb.appendLine("    constructor(")
        for (p in parts) sb.appendLine("        ${p.name}: ${typeOf(p)},")
        sb.appendLine("    ) : this(")
        sb.appendLine("        ${parts.joinToString(" or\n            ") { pack(it) }},")
        sb.appendLine("    )")
        for (p in parts) {
            sb.appendLine()
            sb.appendLine("    val ${p.name}: ${typeOf(p)}")
            sb.appendLine("        get() = ${unpack(p)}")
        }
        if (!isLong) {
            sb.appendLine()
            sb.appendLine("    init {")
            sb.appendLine("        require(packed and ${hexInt(fullMask)}.inv() == 0) { \"$name holds $totalBits bits\" }")
            sb.appendLine("    }")
        }
        sb.appendLine("}")
        sb.appendLine()
        sb.appendLine("object ${name}Codec : Codec<$name> {")
        sb.appendLine("    override val wireSize: WireSize = WireSize.exact(ByteCount(${totalBits / 8}))")
        sb.appendLine()
        sb.appendLine("    override fun decode(")
        sb.appendLine("        buffer: ReadBuffer,")
        sb.appendLine("        context: DecodeContext,")
        sb.appendLine("    ): $name = $name(${read()})")
        sb.appendLine()
        sb.appendLine("    override fun encode(")
        sb.appendLine("        buffer: WriteBuffer,")
        sb.appendLine("        value: $name,")
        sb.appendLine("        context: EncodeContext,")
        sb.appendLine("    ) {")
        sb.appendLine("        ${write()}")
        sb.appendLine("    }")
        sb.appendLine()
        sb.appendLine("    override fun wireSize(")
        sb.appendLine("        value: $name,")
        sb.appendLine("        context: EncodeContext,")
        sb.appendLine("    ): WireSize = wireSize")
        sb.appendLine("}")
        return sb.toString()
    }

    private fun typeOf(p: PackedPart) =
        when (p) {
            is PackedPart.Float32 -> "Float"
            is PackedPart.IntBits -> "Int"
            is PackedPart.Flag -> "Boolean"
        }

    private fun mask(bits: Int): Long = if (bits == 64) -1L else (1L shl bits) - 1

    private fun maskText(bits: Int): String = if (isLong) hexLong(mask(bits)) else hexInt(mask(bits))

    private fun zero() = if (isLong) "0L" else "0"

    private fun one() = if (isLong) "1L" else "1"

    /** The expression that places one part's bits into the packed value. */
    private fun pack(p: PackedPart): String {
        val shift = shiftOf(p)
        val widened = if (isLong) ".toLong()" else ""
        // An Int holding exactly 32 bits needs no mask: every bit pattern is wanted.
        val masked: (String) -> String =
            if (!isLong && p.bits == 32) ({ it }) else ({ "($it and ${maskText(p.bits)})" })
        val bitsOf =
            when (p) {
                is PackedPart.Float32 -> masked("${p.name}.toRawBits()$widened")
                is PackedPart.IntBits -> masked("${checked(p)}$widened")
                is PackedPart.Flag -> "(if (${p.name}) ${one()} else ${zero()})"
            }
        return if (shift == 0) bitsOf else "($bitsOf shl $shift)"
    }

    /** `x` itself when every Int fits, otherwise `x` after a range check (never a silent mask). */
    private fun checked(p: PackedPart.IntBits): String {
        if (p.bits == 32) return p.name
        val range =
            if (p.signed) "${-(1L shl (p.bits - 1))}..${(1L shl (p.bits - 1)) - 1}" else "0..${(1L shl p.bits) - 1}"
        return "${p.name}.also { require(it in $range) { \"${p.name} is \$it, outside $range\" } }"
    }

    private fun unpack(p: PackedPart): String {
        val shift = shiftOf(p)
        val shifted = if (shift == 0) "packed" else "(packed ushr $shift)"
        val toInt = if (isLong) ".toInt()" else ""
        return when (p) {
            is PackedPart.Float32 -> "Float.fromBits($shifted$toInt)"
            is PackedPart.Flag -> "($shifted and ${one()}) != ${zero()}"
            is PackedPart.IntBits ->
                if (p.signed && isLong && shift == 0 && p.bits == 32) {
                    "packed.toInt()"
                } else if (p.signed) {
                    val up = (if (isLong) 64 else 32) - shift - p.bits
                    val lifted = if (up == 0) "packed" else "(packed shl $up)"
                    "($lifted shr ${(if (isLong) 64 else 32) - p.bits})$toInt"
                } else {
                    "($shifted and ${maskText(p.bits)})$toInt"
                }
        }
    }

    private fun read() =
        when (totalBits) {
            8 -> "buffer.readByte().toInt() and 0xFF"
            16 -> "buffer.readShort().toInt() and 0xFFFF"
            32 -> "buffer.readInt()"
            else -> "buffer.readLong()"
        }

    private fun write() =
        when (totalBits) {
            8 -> "buffer.writeByte(value.packed.toByte())"
            16 -> "buffer.writeShort(value.packed.toShort())"
            32 -> "buffer.writeInt(value.packed)"
            else -> "buffer.writeLong(value.packed)"
        }

    private fun hexLong(v: Long) = "0x" + v.toULong().toString(16).uppercase() + "L"

    private fun hexInt(v: Long) = "0x" + v.toString(16).uppercase()

    companion object {
        private val WIDTHS = setOf(8, 16, 32, 64)
    }
}
