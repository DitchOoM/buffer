package com.ditchoom.buffer.codec.processor.wire

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.getDeclaredProperties
import com.google.devtools.ksp.getVisibility
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSFile
import com.google.devtools.ksp.symbol.KSPropertyDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.Visibility

/*
 * The lent-head schema model: what the analyzer reads off `com.ditchoom.buffer.codec.wire`
 * annotations and the emitter turns into code. Names are fully qualified; the emitter imports them.
 */

internal const val WIRE = "com.ditchoom.buffer.codec.wire"

internal enum class WidthM(
    val bytes: Int,
) {
    U8(1),
    U16(2),
    U32(4),
    Vbi(0),
}

internal enum class TagKindM { U8, U16, U32, Vbi, Text, Binary, TextPair }

/** A mask of forbidden ASCII characters below 64, in two groups (see `@Text`). */
internal data class TextRule(
    val encodingForbids: Long,
    val forbids: Long,
) {
    val all: Long get() = encodingForbids or forbids
}

internal class RootM(
    val decl: KSClassDeclaration,
    val pkg: String,
    val framesName: String,
    val messages: String,
    val fields: String,
    val failures: String,
    val encodeFailures: String,
    val lengthField: String,
    val maxLength: Int,
) {
    val packets = ArrayList<PacketM>()
    val blocks = ArrayList<BlockM>()
    val spaceTags = LinkedHashMap<Int, TagKindM>()
    val textRules = LinkedHashSet<TextRule>()

    fun textIndex(rule: TextRule): Int = textRules.indexOf(rule)

    val lengthBits: Int get() = 32 - Integer.numberOfLeadingZeros(maxLength)
}

internal class EntryM(
    val type: Int,
    val name: String,
    val message: String,
    val flags: Int,
)

internal enum class ShapeM { Head, Kinds, Owned }

internal sealed interface FieldM {
    val name: String
    val tag: String

    class Flag(
        override val name: String,
        val type: String,
        val contract: String,
        val mask: Int,
        val hasAccepts: Boolean,
    ) : FieldM {
        override val tag: String get() = name.replaceFirstChar { it.uppercase() }
        var carries: Carried? = null
    }

    class LentText(
        override val name: String,
        override val tag: String,
        val rule: TextRule,
    ) : FieldM

    class Carried(
        override val name: String,
        override val tag: String,
        val carrier: Flag,
        val width: WidthM,
        val nonZero: Boolean,
    ) : FieldM

    class Scalar(
        override val name: String,
        override val tag: String,
        val type: String,
        val contract: String,
        val width: WidthM,
        val nonZero: Boolean,
        val tail: Boolean,
    ) : FieldM

    class Block(
        override val name: String,
        val block: BlockM,
        val tail: Boolean,
    ) : FieldM {
        override val tag: String get() = block.lengthField
    }

    class LentBytes(
        override val name: String,
    ) : FieldM {
        override val tag: String get() = name.replaceFirstChar { it.uppercase() }
    }
}

internal class HookM(
    val type: String,
    val encodeParams: List<String>,
)

internal class PacketM(
    val decl: KSClassDeclaration,
    val root: RootM,
    val entries: List<EntryM>,
    val shape: ShapeM,
    val codecName: String,
    val headName: String,
    val defaultName: String,
    val hook: HookM?,
    val fields: List<FieldM>,
) {
    val pkg: String get() = root.pkg
    val flagFields: List<FieldM.Flag> get() = fields.filterIsInstance<FieldM.Flag>()
    val wireFields: List<FieldM> get() = fields.filter { it !is FieldM.Flag }
    val hasToEnd: Boolean get() = fields.any { it is FieldM.LentBytes }
    val hasLent: Boolean get() = fields.any { it is FieldM.LentText || it is FieldM.LentBytes || (it is FieldM.Block && !it.tail) }
}

internal class TagM(
    val id: Int,
    val kind: TagKindM,
    val name: String,
    val type: String,
    val contract: String,
    val repeated: Boolean,
    val find: Boolean,
    val nonZero: Boolean,
    val field: String,
    val pairValueField: String,
    val rule: TextRule?,
    val hasAccepts: Boolean,
)

internal class BlockM(
    val decl: KSClassDeclaration,
    val root: RootM,
    val name: String,
    val empty: String,
    val tagField: String,
    val lengthField: String,
    val tags: List<TagM>,
) {
    val pkg: String get() = root.pkg
}

/** Reads the schemas of one compilation. Reports every problem through [logger] and answers no model then. */
internal class WireAnalyzer(
    private val logger: KSPLogger,
) {
    var failed = false
        private set

    private fun error(
        message: String,
        at: KSClassDeclaration,
    ) {
        failed = true
        logger.error(message, at)
    }

    fun annotation(
        decl: KSClassDeclaration,
        name: String,
    ): KSAnnotation? = annotations(decl.annotations, name).firstOrNull()

    fun annotations(
        all: Sequence<KSAnnotation>,
        name: String,
    ): List<KSAnnotation> =
        all
            .filter { it.shortName.asString() == name }
            .filter {
                it.annotationType
                    .resolve()
                    .declaration.qualifiedName
                    ?.asString() == "$WIRE.$name"
            }.toList()

    fun prop(
        p: KSPropertyDeclaration,
        name: String,
    ): KSAnnotation? = annotations(p.annotations, name).firstOrNull()

    fun arg(
        a: KSAnnotation,
        name: String,
    ): Any? = a.arguments.firstOrNull { it.name?.asString() == name }?.value

    fun str(
        a: KSAnnotation,
        name: String,
        default: String = "",
    ): String = arg(a, name) as? String ?: default

    fun int(
        a: KSAnnotation,
        name: String,
        default: Int = 0,
    ): Int = arg(a, name) as? Int ?: default

    fun type(
        a: KSAnnotation,
        name: String,
    ): String = ((arg(a, name) as KSType).declaration.qualifiedName!!.asString())

    fun enumName(
        a: KSAnnotation,
        name: String,
        default: String,
    ): String =
        when (val v = arg(a, name)) {
            null -> default
            is KSType -> v.declaration.simpleName.asString()
            is KSClassDeclaration -> v.simpleName.asString()
            else -> v.toString().substringAfterLast('.')
        }

    fun root(decl: KSClassDeclaration): RootM {
        val a = annotation(decl, "Frame")!!
        return RootM(
            decl = decl,
            pkg = decl.packageName.asString(),
            framesName = str(a, "name"),
            messages = type(a, "messages"),
            fields = type(a, "fields"),
            failures = type(a, "failures"),
            encodeFailures = type(a, "encodeFailures"),
            lengthField = str(a, "lengthField"),
            maxLength = int(a, "maxLength", 268_435_455),
        )
    }

    private fun rule(p: KSPropertyDeclaration): TextRule? {
        val a = prop(p, "Text") ?: return null

        fun mask(s: String): Long {
            var m = 0L
            for (c in s) {
                require(c.code < 64) { "@Text forbids ASCII characters below 64 only, not '${c.code}' on ${p.simpleName.asString()}" }
                m = m or (1L shl c.code)
            }
            return m
        }
        return TextRule(mask(str(a, "encodingForbids")), mask(str(a, "forbids")))
    }

    /** Value type -> its [WireContract] object, read once per round by [contracts]. */
    private val contractOf = HashMap<String, KSClassDeclaration>()

    /**
     * Reads the `@WireContract` objects. Each must be an `internal object` (a public one would publish
     * the unchecked conversions it holds), one per value type.
     */
    fun contracts(decls: Sequence<KSClassDeclaration>) {
        for (decl in decls) {
            val name = decl.simpleName.asString()
            val of = type(annotation(decl, "WireContract")!!, "of")
            when {
                decl.classKind != ClassKind.OBJECT || decl.isCompanionObject ->
                    error("@WireContract $name: a contract is an `internal object`, not a ${decl.classKind}", decl)
                decl.getVisibility() != Visibility.INTERNAL ->
                    error(
                        "@WireContract $name is ${decl.getVisibility().name.lowercase()}: a contract is `internal`, so the " +
                            "conversions it holds stay out of $of's public API and the generated code can still call them",
                        decl,
                    )
                contractOf.containsKey(of) ->
                    error("@WireContract $name: $of already has the contract ${contractOf.getValue(of).simpleName.asString()}", decl)
                else -> contractOf[of] = decl
            }
        }
    }

    /** The contract object of [p]'s type, reporting a missing one against [at]. */
    private fun contract(
        p: KSPropertyDeclaration,
        at: KSClassDeclaration,
    ): KSClassDeclaration? {
        val type = fqn(p)
        return contractOf[type] ?: run {
            error(
                "${at.simpleName.asString()}.${p.simpleName.asString()}: $type has no wire contract; declare " +
                    "`@WireContract(${type.substringAfterLast('.')}::class) internal object` beside the schemas",
                at,
            )
            null
        }
    }

    private fun KSClassDeclaration.has(function: String): Boolean = getDeclaredFunctions().any { it.simpleName.asString() == function }

    private fun fqn(p: KSPropertyDeclaration): String =
        p.type
            .resolve()
            .declaration.qualifiedName!!
            .asString()

    private fun width(a: KSAnnotation): WidthM = WidthM.valueOf(enumName(a, "width", "U8"))

    fun block(
        decl: KSClassDeclaration,
        root: RootM,
    ): BlockM {
        val a = annotation(decl, "TagBlock")!!
        val tagField = str(a, "tagField")
        val tags =
            decl
                .getDeclaredProperties()
                .mapNotNull { p ->
                    val t = prop(p, "Tag") ?: error("block ${decl.simpleName.asString()}: ${p.simpleName.asString()} has no @Tag")
                    val contract = contract(p, decl) ?: return@mapNotNull null
                    val kind = TagKindM.valueOf(enumName(t, "kind", "U8"))
                    val rule = rule(p)
                    if ((kind == TagKindM.Text || kind == TagKindM.TextPair) && rule == null) {
                        error("block ${decl.simpleName.asString()}: text tag ${p.simpleName.asString()} needs @Text", decl)
                    }
                    TagM(
                        id = int(t, "id"),
                        kind = kind,
                        name = p.simpleName.asString(),
                        type = fqn(p),
                        contract = contract.qualifiedName!!.asString(),
                        repeated = prop(p, "Repeated") != null,
                        find = prop(p, "Find") != null,
                        nonZero = prop(p, "NonZero") != null,
                        field = str(t, "field").ifEmpty { tagField },
                        pairValueField = str(t, "pairValueField"),
                        rule = rule,
                        hasAccepts = contract.has("accepts"),
                    )
                }.toList()
        for (tag in tags) {
            if (tag.id >= 64) error("block ${decl.simpleName.asString()}: tag ${tag.id} >= 64 is not supported yet", decl)
            tag.rule?.let { root.textRules += it }
        }
        return BlockM(decl, root, str(a, "name"), str(a, "empty", "None"), tagField, str(a, "lengthField"), tags)
    }

    fun space(
        decl: KSClassDeclaration,
        root: RootM,
    ) {
        for (p in decl.getDeclaredProperties()) {
            val t = prop(p, "Tag") ?: continue
            root.spaceTags[int(t, "id")] = TagKindM.valueOf(enumName(t, "kind", "U8"))
        }
    }

    fun packet(
        decl: KSClassDeclaration,
        root: RootM,
        blocksBySchema: Map<String, BlockM>,
    ): PacketM? {
        val packets = annotations(decl.annotations, "Packet")
        val entries =
            packets.map { EntryM(int(it, "type"), str(it, "name"), str(it, "message"), int(it, "flags")) }
        val first = packets.first()
        val kinds = annotation(decl, "Kinds")
        val shape =
            when {
                kinds != null -> ShapeM.Kinds
                enumName(first, "shape", "Head") == "Owned" -> ShapeM.Owned
                else -> ShapeM.Head
            }
        if (entries.size > 1 && kinds == null) {
            error("${decl.simpleName.asString()}: several @Packet need @Kinds", decl)
            return null
        }
        val flags = LinkedHashMap<String, FieldM.Flag>()
        val fields = ArrayList<FieldM>()
        for (p in decl.getDeclaredProperties()) {
            val name = p.simpleName.asString()
            val tag = prop(p, "Field")?.let { str(it, "name") } ?: name.replaceFirstChar { it.uppercase() }
            val nonZero = prop(p, "NonZero") != null
            val tail = prop(p, "Tail") != null
            val flagBits = prop(p, "FlagBits")
            val typeName = fqn(p)
            val field: FieldM =
                when {
                    flagBits != null -> {
                        val from = int(flagBits, "from")
                        val w = int(flagBits, "width")
                        val contract = contract(p, decl) ?: return null
                        FieldM
                            .Flag(name, typeName, contract.qualifiedName!!.asString(), ((1 shl w) - 1) shl from, contract.has("accepts"))
                            .also { flags[name] = it }
                    }
                    prop(p, "CarriedBy") != null -> {
                        val carrier = flags[str(prop(p, "CarriedBy")!!, "carrier")]
                        if (carrier == null) {
                            error("${decl.simpleName.asString()}.$name: @CarriedBy names no earlier @FlagBits field", decl)
                            return null
                        }
                        FieldM.Carried(name, tag, carrier, width(prop(p, "Scalar")!!), nonZero).also { carrier.carries = it }
                    }
                    typeName == "$WIRE.LentText" -> {
                        val r = rule(p) ?: TextRule(0, 0)
                        root.textRules += r
                        FieldM.LentText(name, tag, r)
                    }
                    typeName == "$WIRE.LentBytes" -> FieldM.LentBytes(name)
                    blocksBySchema.containsKey(typeName) -> FieldM.Block(name, blocksBySchema.getValue(typeName), tail)
                    prop(p, "Scalar") != null -> {
                        val contract = contract(p, decl) ?: return null
                        FieldM.Scalar(name, tag, typeName, contract.qualifiedName!!.asString(), width(prop(p, "Scalar")!!), nonZero, tail)
                    }
                    else -> {
                        error(
                            "${decl.simpleName.asString()}.$name: no wire shape (@FlagBits, @Scalar, @Lent text/bytes, a @TagBlock schema)",
                            decl,
                        )
                        return null
                    }
                }
            fields += field
        }
        val hookAnn = annotation(decl, "Check")
        val hook =
            hookAnn?.let {
                val hookType = arg(it, "hook") as KSType
                val hookDecl = hookType.declaration as KSClassDeclaration
                val encode = hookDecl.getDeclaredFunctions().firstOrNull { f -> f.simpleName.asString() == "encode" }
                HookM(hookDecl.qualifiedName!!.asString(), encode?.parameters?.map { p -> p.name!!.asString() } ?: emptyList())
            }
        return PacketM(
            decl = decl,
            root = root,
            entries = entries,
            shape = shape,
            codecName = if (shape == ShapeM.Kinds) str(kinds!!, "name") else str(first, "name"),
            headName = if (shape == ShapeM.Kinds) str(kinds!!, "head") else str(first, "head"),
            defaultName = str(first, "defaultName", "Default"),
            hook = hook,
            fields = fields,
        )
    }

    /** Every file the root's output reads, contracts included, so incremental KSP hands them all back when one changes. */
    fun sources(root: RootM): List<KSFile> =
        (listOf(root.decl) + root.packets.map { it.decl } + root.blocks.map { it.decl } + contractOf.values)
            .mapNotNull { it.containingFile }
            .distinct()
}
