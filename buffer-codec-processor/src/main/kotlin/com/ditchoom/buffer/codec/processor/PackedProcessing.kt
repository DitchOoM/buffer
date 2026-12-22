package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.CodeGenerator
import com.google.devtools.ksp.processing.Dependencies
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.FileLocation
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSNode
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Modifier
import java.io.File

internal const val PACKED_QNAME = "com.ditchoom.buffer.codec.annotations.Packed"
private const val WIRE_ORDER_QNAME = "com.ditchoom.buffer.codec.annotations.WireOrder"

internal fun KSAnnotated.isPacked(): Boolean =
    annotations.any { ann ->
        ann.shortName.asString() == "Packed" &&
            ann.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == PACKED_QNAME
    }

/** The codec object name `@Packed` generates for [decl]. */
internal fun KSClassDeclaration.packedCodecName(): String = "${simpleName.asString()}Codec"

/** One part of a `@Packed` class: its name, how many bytes it takes, where it sits, how it reads and writes. */
internal class PackedPartSpec(
    val name: String,
    val kind: ScalarKind,
    /** Set when the part is a value class over [kind]: its qualified name and the inner property. */
    val wrapperName: String?,
    val wrapperProperty: String?,
    val order: Endianness,
    /** Bit position of the part's lowest bit. */
    val shift: Int,
)

internal class PackedSpec(
    val packageName: String,
    val name: String,
    val storage: String,
    val storageProperty: String,
    val publicFactory: Boolean,
    val parts: List<PackedPartSpec>,
    val usedBytes: Int,
)

internal sealed interface PackedAnalysis {
    class Ok(
        val spec: PackedSpec,
    ) : PackedAnalysis

    class Err(
        val message: String,
        val node: KSNode,
    ) : PackedAnalysis
}

private val STORAGE_BYTES = mapOf("kotlin.Int" to 4, "kotlin.UInt" to 4, "kotlin.Long" to 8, "kotlin.ULong" to 8)

private fun KSAnnotation.orderArg(argName: String): Endianness? {
    val value = arguments.firstOrNull { it.name?.asString() == argName }?.value
    val entry =
        when (value) {
            is KSType -> value.declaration.simpleName.asString()
            is KSClassDeclaration -> value.simpleName.asString()
            else -> value?.toString()?.substringAfterLast('.')
        }
    return entry?.let { runCatching { Endianness.valueOf(it) }.getOrNull() }
}

internal fun analyzePacked(decl: KSClassDeclaration): PackedAnalysis {
    val name = decl.simpleName.asString()
    val qname = decl.qualifiedName?.asString() ?: name

    fun err(
        message: String,
        node: KSNode = decl,
    ) = PackedAnalysis.Err(message, node)
    if (decl.annotations.any { it.shortName.asString() == "ProtocolMessage" }) {
        return err(
            "$qname is both @Packed and @ProtocolMessage. " +
                "Pick one: @Packed packs several parts into one value and generates its own codec.",
        )
    }
    if (decl.classKind != ClassKind.CLASS || !decl.isValueClassDecl() || decl.parentDeclaration != null) {
        return err(
            "@Packed goes on a top-level `@JvmInline value class`, but $qname is not one. " +
                "Write: @Packed @JvmInline value class $name internal constructor(val bits: Long) { val x: Short get() = unpackX() ... }",
        )
    }
    val ctorProp =
        decl.primaryConstructor
            ?.parameters
            ?.singleOrNull()
            ?: return err("$qname needs one primary constructor property: `internal constructor(val bits: Long)`.")
    val storageQname =
        ctorProp.type
            .resolve()
            .declaration.qualifiedName
            ?.asString()
    val storageBytes = STORAGE_BYTES[storageQname]
    val storageName = storageQname?.substringAfterLast('.') ?: "Long"
    val ctorName = ctorProp.name?.asString() ?: "bits"
    if (storageBytes == null || ctorProp.isVar || !ctorProp.isVal) {
        return err(
            "@Packed storage must be one `val` of type Int, UInt, Long or ULong, " +
                "but $qname has `$ctorName: ${storageQname ?: "<unresolved>"}`. " +
                "Write: value class $name internal constructor(val bits: Long)",
            ctorProp,
        )
    }
    val ctor = decl.primaryConstructor!!
    if (ctor.getVisibility() != com.google.devtools.ksp.symbol.Visibility.INTERNAL) {
        return err(
            "$qname's constructor must be `internal`, so the generated factory $name(...) is the way in " +
                "and no caller can pass spare bits. " +
                "Write: value class $name internal constructor(val $ctorName: $storageName)",
            ctor,
        )
    }
    val classOrder = decl.annotations.first { it.shortName.asString() == "Packed" }.orderArg("wireOrder") ?: Endianness.Default
    val props =
        decl
            .getDeclaredProperties()
            .filter { it.simpleName.asString() != ctorProp.name?.asString() && Modifier.PRIVATE !in it.modifiers }
            .toList()
    val widths = mutableListOf<Int>()
    val raw = mutableListOf<PackedPartSpec>()
    for (p in props) {
        val pn = p.simpleName.asString()
        if (p.isMutable) {
            return err("part `$pn` of $qname is a `var`. A part is a `val` read from the packed bits.", p)
        }
        if (p.extensionReceiver != null) continue
        val explicitType = p.type.element
        // KSP2 gives an implicit type an element of its own, so a missing `: Type` is read off the source line.
        val writtenType = explicitType != null && sourceWindow(p)?.let { Regex("""\b$pn\s*:""").containsMatchIn(it) } != false
        if (!writtenType) {
            return err(
                "part `$pn` of $qname has no declared type. " +
                    "Write it: `val $pn: Short get() = unpack${pn.cap()}()`; the type is what the build reads.",
                p,
            )
        }
        val type = p.type.resolve()
        if (type.isError || type.isMarkedNullable) {
            return err(
                "part `$pn` of $qname has type `${type.declaration.simpleName.asString()}${if (type.isMarkedNullable) "?" else ""}`. " +
                    "A part is a non-null Boolean, Byte, UByte, Short, UShort, Int, UInt or Float.",
                p,
            )
        }
        val tdecl = type.declaration as? KSClassDeclaration
        var kind = SUPPORTED_SCALARS[type.declaration.qualifiedName?.asString()]
        var wrapperName: String? = null
        var wrapperProperty: String? = null
        if (kind == null && tdecl != null && tdecl.classKind == ClassKind.ENUM_CLASS) {
            return err(
                "part `$pn` of $qname is the enum ${tdecl.simpleName.asString()}, " +
                    "which has no fixed width (an enum rides the wire as a varint). " +
                    "Use a Byte or Short part and convert it in an extension function.",
                p,
            )
        }
        if (kind == null && tdecl != null && tdecl.isValueClassDecl()) {
            val inner = tdecl.primaryConstructor?.parameters?.singleOrNull()
            kind =
                inner
                    ?.type
                    ?.resolve()
                    ?.declaration
                    ?.qualifiedName
                    ?.asString()
                    ?.let { SUPPORTED_SCALARS[it] }
            if (kind != null) {
                wrapperName = tdecl.qualifiedName?.asString()
                wrapperProperty = inner!!.name?.asString()
            }
        }
        if (kind == null) {
            return err(
                "part `$pn` of $qname has type `${type.declaration.qualifiedName?.asString()}`, which @Packed cannot pack. " +
                    "Use Boolean, Byte, UByte, Short, UShort, Int, UInt, Float, or a value class over one of these.",
                p,
            )
        }
        if (kind.width == 8) {
            return err(
                "part `$pn` of $qname is ${kind.name}, 8 bytes, which fills a Long alone. Packing needs several parts: " +
                    "wrap it plainly with `@ProtocolMessage @JvmInline value class X(val $pn: ${kind.name})` instead.",
                p,
            )
        }
        val missingUnpack = unpackProblem(p, pn)
        if (missingUnpack != null) return err(missingUnpack, p)
        val order =
            p.annotations
                .firstOrNull {
                    it.shortName.asString() == "WireOrder" &&
                        it.annotationType
                            .resolve()
                            .declaration.qualifiedName
                            ?.asString() == WIRE_ORDER_QNAME
                }?.orderArg("order") ?: classOrder
        widths += kind.width
        raw += PackedPartSpec(pn, kind, wrapperName, wrapperProperty, order, 0)
    }
    if (raw.size < 2) {
        return err(
            "$qname has ${raw.size} part${if (raw.size == 1) "" else "s"}. @Packed packs several; one value needs no packing, " +
                "write a plain `@ProtocolMessage @JvmInline value class $name(val x: Short)`.",
        )
    }
    val used = widths.sum()
    if (used > storageBytes) {
        return err(
            "$qname's parts need $used bytes but `$ctorName: $storageName` holds $storageBytes. " +
                "Use a bigger storage type or drop a part.",
            ctorProp,
        )
    }
    var remaining = used * 8
    val placed =
        raw.map { part ->
            remaining -= part.kind.width * 8
            PackedPartSpec(part.name, part.kind, part.wrapperName, part.wrapperProperty, part.order, remaining)
        }
    val publicFactory = Modifier.INTERNAL !in decl.modifiers && Modifier.PRIVATE !in decl.modifiers
    return PackedAnalysis.Ok(
        PackedSpec(
            decl.packageName.asString(),
            name,
            storageName,
            ctorProp.name!!.asString(),
            publicFactory,
            placed,
            used,
        ),
    )
}

private fun String.cap() = replaceFirstChar { it.uppercase() }

/** The property's source line and the next (a getter may sit on the next one), or null when KSP has no readable file. */
private fun sourceWindow(p: com.google.devtools.ksp.symbol.KSPropertyDeclaration): String? {
    val location = p.location as? FileLocation ?: return null
    val lines = runCatching { File(location.filePath).readLines() }.getOrNull() ?: return null
    return lines.drop(location.lineNumber - 1).take(2).joinToString(" ")
}

/**
 * KSP cannot read a getter body, so this reads the one source line of the getter: the rule is that a part's
 * getter is written `get() = unpackName()`. A computed property has no backing field either, and would
 * otherwise be taken for a part.
 */
private fun unpackProblem(
    p: com.google.devtools.ksp.symbol.KSPropertyDeclaration,
    pn: String,
): String? {
    val owner = (p.parentDeclaration as? KSClassDeclaration)?.simpleName?.asString() ?: "the class"
    val hint =
        "`$pn` has no backing field, so @Packed takes it as a part, but its getter is not `get() = unpack${pn.cap()}()`. " +
            "A computed property cannot sit in a @Packed class: write it as an extension function, `val $owner.$pn: ... get() = ...`."
    val window = sourceWindow(p) ?: return null
    return if (Regex("""get\(\)\s*=\s*unpack${pn.cap()}\(\)""").containsMatchIn(window)) null else hint
}

internal class PackedProcessing(
    private val codeGenerator: CodeGenerator,
    private val logger: KSPLogger,
) {
    /** Returns the symbols that must wait for a later round. */
    fun process(resolver: Resolver): List<KSAnnotated> {
        val deferred = mutableListOf<KSAnnotated>()
        for (symbol in resolver.getSymbolsWithAnnotation(PACKED_QNAME)) {
            if (symbol !is KSClassDeclaration) continue
            // Not validate()d: the getters call functions that do not exist yet, and a part with no declared
            // type must reach analyzePacked to get its own error instead of waiting for a round that never comes.
            when (val result = analyzePacked(symbol)) {
                is PackedAnalysis.Err -> logger.error(result.message, result.node)
                is PackedAnalysis.Ok -> {
                    val file = symbol.containingFile ?: continue
                    codeGenerator
                        .createNewFile(Dependencies(aggregating = false, file), result.spec.packageName, "${result.spec.name}Packed")
                        .bufferedWriter()
                        .use { it.write(PackedEmitter.render(result.spec)) }
                }
            }
        }
        return deferred
    }
}
