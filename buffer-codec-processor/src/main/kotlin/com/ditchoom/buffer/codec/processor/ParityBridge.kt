package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.symbol.KSClassDeclaration

/** The KSP option that turns the parity harness on: `ksp { arg(PARITY_OPTION, "true") }`. Test builds only. */
internal const val PARITY_OPTION = "buffer.codec.lentParity"

/** The package of everything the harness generates. */
internal const val PARITY_PKG = "com.ditchoom.buffer.codec.parity"

/**
 * The differential parity harness: every `@ProtocolMessage` schema the owned path generated is
 * also bridged into the lent IR (one synthetic `@Frame` root each, type 1), so the lent emitter
 * produces a head codec for it beside the owned codec. A schema with any field the lent path cannot
 * express is recorded, with the reason, in the ledger instead; nothing is skipped silently.
 *
 * Per bridged schema the harness also emits a `ParityCase` (random valid values, lent encode, lent
 * decode back into the owned type) that the parity test drives against the owned codec.
 */
internal class ParityBridge {
    private class Bridged(
        val decl: KSClassDeclaration,
        val shape: CodecShape,
        val ident: String,
        val packet: LentPacket,
        /** Per field: the Kotlin type and a random-value expression over `r: kotlin.random.Random`. */
        val randoms: List<String>,
    )

    private val bridged = ArrayList<Bridged>()
    private val ledger = ArrayList<String>()
    private val idents = HashSet<String>()
    private val tags = linkedSetOf("RemainingLength")
    private val valueContracts = LinkedHashMap<String, FieldSpec.ValueClassScalar>()

    fun unsupported(
        schema: String,
        reason: String,
    ) {
        ledger += "$schema: $reason"
    }

    /** Bridges one owned shape, or records why it cannot be. */
    fun offer(
        decl: KSClassDeclaration,
        shape: CodecShape,
    ) {
        val schema = decl.qualifiedName!!.asString()
        val refused =
            when {
                shape.isSingletonObject -> "an object (no fields)"
                shape.payloadTypeParameter != null -> "a generic payload type parameter"
                shape.framedBy != null -> "@FramedBy"
                decl.typeParameters.isNotEmpty() -> "type parameters"
                shape.fields.isEmpty() -> "no fields"
                else -> null
            }
        if (refused != null) return unsupported(schema, refused)
        val ident = identFor(decl.simpleName.asString())
        val root =
            LentRoot(
                decl = decl,
                pkg = PARITY_PKG,
                framesName = "${ident}ParityFrames",
                messages = "$PARITY_PKG.ParityMessage",
                fields = "$PARITY_PKG.ParityField",
                failures = "$PARITY_PKG.ParityFailures",
                encodeFailures = "$PARITY_PKG.ParityEncodeFailures",
                lengthField = "RemainingLength",
                maxLength = 268_435_455,
            )
        val fields = ArrayList<LentField>()
        val randoms = ArrayList<String>()
        for (f in shape.fields) {
            val tag = cap(f.name)
            val mapped: Pair<LentField, String>? =
                when (f) {
                    is FieldSpec.Scalar ->
                        scalar(f.kind, f.wireBytes, f.resolvedWireOrder)?.let { (type, w) ->
                            LentField.Scalar(f.name, tag, type, "$PARITY_PKG.Parity${f.kind.name}Wire", w, false, Tail.No, false) to
                                randomOf(f.kind)
                        }
                    is FieldSpec.ValueClassScalar ->
                        scalar(f.innerKind, f.wireBytes, f.valueClassWireOrder)?.let { (_, w) ->
                            val type = f.valueClassType.canonicalName
                            valueContracts[type] = f
                            LentField.Scalar(f.name, tag, type, "$PARITY_PKG.${contractName(type)}", w, false, Tail.No, false) to
                                "$type(${randomOf(f.innerKind)})"
                        }
                    is FieldSpec.LengthPrefixedString ->
                        if (f.prefixWidth == 2 &&
                            f.prefixWireOrder != Endianness.Little &&
                            f.valueClass == null &&
                            f.textPolicy == TextPolicyRef.Default
                        ) {
                            val rule = TextRule(0, 0)
                            root.textRules += rule
                            LentField.LentText(f.name, tag, rule) to "randomText(r)"
                        } else {
                            null
                        }
                    else -> null
                }
            if (mapped == null) return unsupported(schema, "field ${f.name}: ${describe(f)}")
            fields += mapped.first
            randoms += mapped.second
            tags += tag
        }
        val packet =
            LentPacket(
                decl = decl,
                root = root,
                entries = listOf(LentEntry(1, "${ident}Lent", ident, 0)),
                shape = LentOutput.Head,
                codecName = "${ident}Lent",
                headName = "${ident}LentHead",
                defaultName = "Default",
                hook = null,
                fields = fields,
            )
        root.packets += packet
        idents += ident
        bridged += Bridged(decl, shape, ident, packet, randoms)
    }

    private fun identFor(simple: String): String {
        var ident = simple
        var k = 2
        while (ident in idents) ident = "${simple}_${k++}"
        return ident
    }

    private fun contractName(type: String): String = "Parity" + type.substringAfterLast('.').replace("$", "") + "Wire"

    /** The lent scalar type and width of [kind] at [wireBytes], or null when the lent path has none. */
    private fun scalar(
        kind: ScalarKind,
        wireBytes: Int,
        order: Endianness,
    ): Pair<String, WireWidth.Fixed>? {
        if (order == Endianness.Little || wireBytes != kind.width || wireBytes !in setOf(1, 2, 4)) return null
        return "kotlin.${kind.name}" to WireWidth.Fixed(wireBytes)
    }

    private fun describe(f: FieldSpec): String =
        when (f) {
            is FieldSpec.Scalar ->
                when {
                    f.resolvedWireOrder == Endianness.Little -> "little-endian ${f.kind}"
                    f.wireBytes != f.kind.width -> "${f.kind} narrowed to @WireBytes(${f.wireBytes})"
                    else -> "${f.kind} (${f.wireBytes}-byte scalars; the lent contract carries an Int)"
                }
            is FieldSpec.ValueClassScalar -> "value class over ${f.innerKind} (${f.wireBytes} bytes, ${f.valueClassWireOrder})"
            is FieldSpec.LengthPrefixedString ->
                when {
                    f.prefixWidth != 2 -> "text with a ${f.prefixWidth}-byte prefix"
                    f.valueClass != null -> "text in a value class"
                    f.textPolicy != TextPolicyRef.Default -> "text under @UseTextPolicy"
                    else -> "little-endian text prefix"
                }
            else -> f::class.simpleName!!
        }

    private fun randomOf(kind: ScalarKind): String =
        when (kind) {
            ScalarKind.Boolean -> "r.nextBoolean()"
            ScalarKind.UByte -> "r.nextInt().toUByte()"
            ScalarKind.Byte -> "r.nextInt().toByte()"
            ScalarKind.UShort -> "r.nextInt().toUShort()"
            ScalarKind.Short -> "r.nextInt().toShort()"
            ScalarKind.UInt -> "r.nextInt().toUInt()"
            ScalarKind.Int -> "r.nextInt()"
            ScalarKind.Float -> "Float.fromBits(r.nextInt())"
            else -> error("no lent scalar for $kind")
        }

    /** Writes the shared enums and hooks, the contracts, each bridged schema's lent codec and case, and the ledger. */
    fun write(codeGenerator: CodeGenerator) {
        val deps = Dependencies(aggregating = true, *bridged.mapNotNull { it.decl.containingFile }.distinct().toTypedArray())

        fun file(
            name: String,
            text: String,
        ) = codeGenerator.createNewFile(deps, PARITY_PKG, name).bufferedWriter().use { it.write(internal(text)) }
        file("ParityShared", shared())
        for (b in bridged) {
            file(b.packet.root.framesName, WireEmitter.frames(b.packet.root))
            file(b.packet.codecName, WireEmitter.packet(b.packet))
            file("${b.ident}Parity", case(b))
        }
        file("ParityCases", cases())
    }

    /** Harness output stays inside the test module: the schemas it bridges may be internal. */
    private fun internal(text: String): String = text.replace(PUBLIC, "internal ")

    private fun shared(): String =
        buildString {
            append(HEADER)
            append("import com.ditchoom.buffer.codec.wire.DecodeFailures\n")
            append("import com.ditchoom.buffer.codec.wire.EncodeFailures\n\n")
            append("/** One entry per bridged schema. */\n")
            append("public enum class ParityMessage { ${bridged.joinToString(", ") { it.ident }} }\n\n")
            append("/** Every field tag of the bridged schemas. */\n")
            append("public enum class ParityField { ${tags.joinToString(", ")} }\n\n")
            append("public object ParityFailures : DecodeFailures<ParityMessage, ParityField>\n\n")
            append("public object ParityEncodeFailures : EncodeFailures<ParityMessage, ParityField>\n\n")
            for (k in listOf("Boolean", "UByte", "Byte", "UShort", "Short", "UInt", "Int", "Float")) {
                val (from, to) =
                    when (k) {
                        "Boolean" -> "raw != 0" to "if (value) 1 else 0"
                        "UByte" -> "raw.toUByte()" to "value.toInt()"
                        "Byte" -> "raw.toByte()" to "value.toInt()"
                        "UShort" -> "raw.toUShort()" to "value.toInt()"
                        "Short" -> "raw.toShort()" to "value.toInt()"
                        "UInt" -> "raw.toUInt()" to "value.toInt()"
                        "Int" -> "raw" to "value"
                        else -> "Float.fromBits(raw)" to "value.toRawBits()"
                    }
                append("internal object Parity${k}Wire {\n")
                append("    fun fromWire(raw: Int): $k = $from\n\n")
                append("    fun toWire(value: $k): Int = $to\n")
                append("}\n\n")
            }
            for ((type, f) in valueContracts) {
                val (from, to) =
                    when (f.innerKind) {
                        ScalarKind.Boolean -> "raw != 0" to "if (value.${f.innerPropertyName}) 1 else 0"
                        ScalarKind.UByte -> "raw.toUByte()" to "value.${f.innerPropertyName}.toInt()"
                        ScalarKind.Byte -> "raw.toByte()" to "value.${f.innerPropertyName}.toInt()"
                        ScalarKind.UShort -> "raw.toUShort()" to "value.${f.innerPropertyName}.toInt()"
                        ScalarKind.Short -> "raw.toShort()" to "value.${f.innerPropertyName}.toInt()"
                        ScalarKind.UInt -> "raw.toUInt()" to "value.${f.innerPropertyName}.toInt()"
                        ScalarKind.Int -> "raw" to "value.${f.innerPropertyName}"
                        else -> "Float.fromBits(raw)" to "value.${f.innerPropertyName}.toRawBits()"
                    }
                append("internal object ${contractName(type)} {\n")
                append("    fun fromWire(raw: Int): $type = $type($from)\n\n")
                append("    fun toWire(value: $type): Int = $to\n")
                append("}\n\n")
            }
        }

    private fun case(b: Bridged): String {
        val type = b.shape.messageClassName.canonicalName
        val codec = b.shape.packageName + "." + b.shape.codecSimpleName
        val lent = b.packet.codecName
        val values =
            b.packet.fields.joinToString(",\n            ") { f ->
                when (f) {
                    is LentField.Scalar -> "${f.name} = head.${WireEmitter.scalarAccess(b.packet, f)}"
                    is LentField.LentText -> "${f.name} = head.${f.name}(input)"
                    else -> error("parity field ${f.name}")
                }
            }
        val args = b.packet.fields.joinToString(", ") { "value.${it.name}" }
        val sizeArgs =
            b.packet.fields
                .filterIsInstance<LentField.LentText>()
                .joinToString(", ") { "value.${it.name}" }
        val randoms =
            b.packet.fields
                .zip(b.randoms)
                .joinToString(",\n            ") { (f, r) -> "${f.name} = $r" }
        return buildString {
            append(HEADER)
            append("import com.ditchoom.buffer.ReadBuffer\n")
            append("import com.ditchoom.buffer.WriteBuffer\n")
            append("import com.ditchoom.buffer.codec.Codec\n")
            append("import com.ditchoom.buffer.codec.wire.FixedHeader\n")
            append("import com.ditchoom.buffer.codec.wire.FramePeek\n")
            append("import kotlin.random.Random\n\n")
            append("/** ${b.decl.qualifiedName!!.asString()} through both shapes. */\n")
            append("public object ${b.ident}Parity : ParityCase<$type> {\n")
            append("    override val name: String = \"${b.decl.qualifiedName!!.asString()}\"\n\n")
            append("    override val owned: Codec<$type> = $codec\n\n")
            append("    override fun random(r: Random): $type =\n")
            append("        $type(\n            $randoms,\n        )\n\n")
            append("    override fun lentWireSize(value: $type): Int = $lent.wireSize($sizeArgs)\n\n")
            append("    override fun lentEncode(\n        out: WriteBuffer,\n        value: $type,\n    ) {\n")
            append("        $lent.encodeInto(out, $args)\n    }\n\n")
            append(
                "    override fun lentPeek(\n        input: ReadBuffer,\n        maxPacketBytes: Int,\n    ): FramePeek = ${b.packet.root.framesName}.peek(input, maxPacketBytes)\n\n",
            )
            append("    override fun lentDecode(\n        input: ReadBuffer,\n        frame: FixedHeader,\n    ): $type {\n")
            append("        val head = $lent.head(input, frame)\n")
            append("        return $type(\n            $values,\n        )\n    }\n")
            append("}\n")
        }
    }

    private fun cases(): String =
        buildString {
            append(HEADER)
            append("/** Every bridged schema, and the ledger of those the lent path cannot express yet. */\n")
            append("public object ParityCases {\n")
            append("    public val all: List<ParityCase<*>> =\n        listOf(\n")
            for (b in bridged.sortedBy { it.decl.qualifiedName!!.asString() }) append("            ${b.ident}Parity,\n")
            append("        )\n\n")
            append("    /** `schema: reason`, sorted. */\n")
            append("    public val ledger: List<String> =\n        listOf(\n")
            for (line in ledger.sorted()) {
                append(
                    "            \"${line.replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")}\",\n",
                )
            }
            append("        )\n")
            append("}\n")
        }

    private companion object {
        const val HEADER =
            "// Generated by buffer-codec-processor's parity harness. Do not edit.\n" +
                "@file:Suppress(\"ktlint\", \"RedundantVisibilityModifier\", \"UNUSED_PARAMETER\", " +
                "\"UNUSED_VARIABLE\", \"NAME_SHADOWING\")\n\n" +
                "package $PARITY_PKG\n\n"

        val PUBLIC = Regex("(?<![@\\w])public ")

        fun cap(s: String): String = s.replaceFirstChar { it.uppercase() }
    }
}
