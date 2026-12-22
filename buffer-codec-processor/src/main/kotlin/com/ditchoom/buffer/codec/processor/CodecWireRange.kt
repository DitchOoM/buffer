package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.Modifier
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

/*
 * The size range of a generated codec, composed from its fields.
 *
 * Every generated codec states `override val wireSize`, the range of its TYPE (what every value fits), as
 * `exact(fixed) + a + b ...`: fixed fields are exact, a length-prefixed string is bounded by its prefix,
 * a list is `element.repeatedAtLeast(0)`, a nested or `@UseCodec` field is that codec's own range, a
 * sealed dispatcher is `or` over its variants. When the range is not exact it also states
 * `wireSize(value, context)`, the range of THAT value, from lengths, counts and flags in O(1): text is
 * sized by the policy's CharWidth (never scanned), a list by its element range times its size.
 *
 * A codec whose range has a maximum implements `BoundedCodec`. Whether a referenced codec is bounded is
 * decided here, at generation time, from its own shape (or, for a hand-written codec, from its
 * supertypes). A reference that leads back to the codec being generated (a recursive message) is
 * `atLeast(0)`: reading the other codec's range during initialisation would read a half-built object.
 */

internal val BOUNDED_CODEC_CN = ClassName("com.ditchoom.buffer.codec", "BoundedCodec")
private val BYTE_COUNT_CN = ClassName("com.ditchoom.buffer", "ByteCount")
private val SIZE_BEHIND_PREFIX_MN = MemberName("com.ditchoom.buffer.codec", "sizeBehindPrefix", isExtension = true)
private val BYTES_MN = MemberName("com.ditchoom.buffer", "bytes", isExtension = true)

/** What the builders add to a codec type: its static range, whether it has a maximum, and the per-value range if not exact. */
internal class WireRange(
    val static: CodeBlock,
    val bounded: Boolean,
    val perValue: FunSpec?,
) {
    /** The codec's super-interface: [BOUNDED_CODEC_CN] when the range has a maximum, else `Codec`. */
    fun codecInterface(
        message: TypeName,
        encoderOnly: Boolean = false,
    ): TypeName =
        when {
            encoderOnly -> ENCODER_CN
            bounded -> BOUNDED_CODEC_CN
            else -> CODEC_CN
        }.parameterizedBy(message)

    /** `override val wireSize` and, when the range is not exact, `override fun wireSize(value, context)`. */
    fun addTo(
        builder: TypeSpec.Builder,
        encoderOnly: Boolean = false,
    ): TypeSpec.Builder {
        // An `Encoder` has no `wireSize` property to override: the static size is the codec's own.
        builder.addProperty(
            PropertySpec
                .builder("wireSize", WIRE_SIZE_CN)
                .also { if (!encoderOnly) it.addModifiers(KModifier.OVERRIDE) }
                .initializer(static)
                .build(),
        )
        perValue?.let { builder.addFunction(it) }
        return builder
    }
}

/** A codec the field or variant refers to: the message it codes when it is a generated one, and the codec itself. */
internal class CodecRef(
    val message: ClassName?,
    val codec: ClassName,
)

/** One piece of a size: a fixed number of bytes, or a variable range with how to state it for the type and for one value. */
private sealed interface SizePart {
    class Fixed(
        val bytes: Int,
    ) : SizePart

    class Variable(
        val static: CodeBlock,
        val bounded: Boolean,
        val perValue: CodeBlock,
        /** Fixed bytes written ahead of the variable part (a length prefix); they join the message's fixed total. */
        val prefixBytes: Int = 0,
    ) : SizePart
}

/**
 * Answers, at generation time, what a referenced codec's range looks like: whether it has a maximum, and whether
 * reading it from a given codec would loop. Looks messages up through the [Resolver] and analyses them with the
 * emitter's own analysis, so a nested message is judged by the same shape the codec for it is generated from.
 */
internal class SizeGraph(
    private val resolver: Resolver,
) {
    private sealed interface Node {
        val refs: List<CodecRef>

        class Plain(
            val shape: CodecShape,
            override val refs: List<CodecRef>,
        ) : Node

        class Dispatch(
            val shape: DispatchShape,
            override val refs: List<CodecRef>,
        ) : Node

        data object Unanalysable : Node {
            override val refs: List<CodecRef> get() = emptyList()
        }
    }

    private val nodes = HashMap<ClassName, Node>()
    private val bounds = HashMap<ClassName, Boolean>()

    /** The static range of [ref] as read by the codec [self]: its own `wireSize`, or `atLeast(0)` when that leads back to [self]. */
    fun staticOf(
        ref: CodecRef,
        self: ClassName,
    ): Pair<CodeBlock, Boolean> =
        if (reaches(ref, self)) {
            unbounded() to false
        } else {
            CodeBlock.of("%T.wireSize", ref.codec) to isBounded(ref)
        }

    private fun reaches(
        from: CodecRef,
        target: ClassName,
    ): Boolean {
        val seen = HashSet<ClassName>()
        val stack = ArrayDeque<CodecRef>().apply { addLast(from) }
        while (stack.isNotEmpty()) {
            val ref = stack.removeLast()
            if (ref.codec == target) return true
            if (!seen.add(ref.codec)) continue
            val message = ref.message ?: continue
            node(message).refs.forEach(stack::addLast)
        }
        return false
    }

    private fun isBounded(ref: CodecRef): Boolean {
        val message = ref.message
        val node = message?.let { node(it) }
        return when (node) {
            null, Node.Unanalysable -> implementsBounded(ref.codec)
            is Node.Plain -> bounds.getOrPut(ref.codec) { plainParts(node.shape, this, ref.codec).all { it.isBounded() } }
            is Node.Dispatch -> bounds.getOrPut(ref.codec) { dispatchRange(node.shape, this, ref.codec).bounded }
        }
    }

    private fun implementsBounded(codec: ClassName): Boolean =
        resolver
            .getClassDeclarationByName(resolver.getKSNameFromString(codec.canonicalName))
            ?.getAllSuperTypes()
            ?.any { it.declaration.qualifiedName?.asString() == BOUNDED_CODEC_CN.canonicalName } == true

    private fun node(message: ClassName): Node =
        nodes.getOrPut(message) {
            val declaration =
                resolver.getClassDeclarationByName(resolver.getKSNameFromString(message.canonicalName))
                    ?: return@getOrPut Node.Unanalysable
            analyse(declaration)
        }

    private fun analyse(declaration: KSClassDeclaration): Node {
        if (Modifier.SEALED in declaration.modifiers && declaration.classKind == ClassKind.INTERFACE) {
            val result =
                when (val onResult = analyzeDispatchOnSealedDispatcher(declaration)) {
                    DispatchAnalysisResult.NotApplicable -> analyzeSealedDispatcher(declaration)
                    else -> onResult
                }
            val shape = (result as? DispatchAnalysisResult.Supported)?.shape ?: return Node.Unanalysable
            return Node.Dispatch(shape, shape.variants.map { CodecRef(it.className, it.codecClassName) })
        }
        val shape = (analyze(declaration) as? AnalysisResult.Supported)?.shape ?: return Node.Unanalysable
        return Node.Plain(shape, shape.fields.flatMap { it.codecRefs() })
    }
}

private fun SizePart.isBounded(): Boolean =
    when (this) {
        is SizePart.Fixed -> true
        is SizePart.Variable -> bounded
    }

private fun unbounded(): CodeBlock = CodeBlock.of("%T.atLeast(%T.ZERO)", WIRE_SIZE_CN, BYTE_COUNT_CN)

private fun exactBytes(bytes: Int): CodeBlock = CodeBlock.of("%T.exact(%L.%M)", WIRE_SIZE_CN, bytes, BYTES_MN)

private fun codecRefOf(
    message: ClassName,
    codec: ClassName,
) = CodecRef(message, codec)

/** Every codec this field reads or writes through, for the reference graph. */
private fun FieldSpec.codecRefs(): List<CodecRef> =
    when (this) {
        is FieldSpec.ProtocolMessageScalar -> listOf(codecRefOf(fieldType, codecType))
        is FieldSpec.LengthPrefixedMessage -> listOf(codecRefOf(messageType, codecType))
        is FieldSpec.LengthFromMessage -> listOf(codecRefOf(messageType, codecType))
        is FieldSpec.UseCodecScalar -> listOf(CodecRef(null, codecType))
        is FieldSpec.LengthPrefixedUseCodecPayload -> listOf(CodecRef(null, payloadCodecType))
        is FieldSpec.LengthPrefixedUseCodecList -> spec.codecRefs()
        is FieldSpec.RemainingBytesProtocolMessageList -> listOf(codecRefOf(elementClassName, elementCodecClassName))
        is FieldSpec.LengthFromList -> listOf(codecRefOf(elementClassName, elementCodecClassName))
        is FieldSpec.CountPrefixedProtocolMessageList -> listOf(codecRefOf(elementClassName, elementCodecClassName))
        is FieldSpec.DeferredPayload ->
            when (val source = source) {
                is PayloadCodecSource.UserCodecObject -> listOf(CodecRef(null, source.codecType))
                is PayloadCodecSource.ConstructorInjected -> emptyList()
            }
        is FieldSpec.Conditional -> inner.codecRefs()
        else -> emptyList()
    }

private fun LengthPrefixedListSpec.codecRefs(): List<CodecRef> =
    listOf(CodecRef(null, codecType), codecRefOf(elementClassName, elementCodecClassName))

private fun ConditionalInner.codecRefs(): List<CodecRef> =
    when (this) {
        is ConditionalInner.UseCodecScalar -> listOf(CodecRef(null, codecType))
        is ConditionalInner.ProtocolMessageScalar -> listOf(codecRefOf(fieldType, codecType))
        is ConditionalInner.LengthPrefixedUseCodecPayload -> listOf(CodecRef(null, payloadCodecType))
        is ConditionalInner.LengthPrefixedUseCodecList -> spec.codecRefs()
        else -> emptyList()
    }

/** The range of a message codec: static, bounded or not, and the per-value override when the range is not exact. */
internal fun buildWireRange(
    shape: CodecShape,
    sizes: SizeGraph,
    messageType: TypeName = shape.messageClassName,
): WireRange {
    val self = ClassName(shape.packageName, shape.codecSimpleName)
    return composeRange(plainParts(shape, sizes, self), messageType)
}

private fun plainParts(
    shape: CodecShape,
    sizes: SizeGraph,
    self: ClassName,
): List<SizePart> {
    val discriminator =
        (shape.singletonDispatchDiscriminator?.wireWidth ?: WireWidth.Zero).requireFixed("singletonDiscriminator")
    val parts = mutableListOf<SizePart>(SizePart.Fixed(discriminator))
    for (field in shape.fields) parts += fieldPart(field, sizes, self)
    return parts
}

private fun composeRange(
    parts: List<SizePart>,
    messageType: TypeName,
): WireRange {
    val variable = parts.filterIsInstance<SizePart.Variable>()
    val fixed = parts.filterIsInstance<SizePart.Fixed>().sumOf { it.bytes } + variable.sumOf { it.prefixBytes }
    if (variable.isEmpty()) return WireRange(exactBytes(fixed), bounded = true, perValue = null)
    val bounded = variable.all { it.bounded }
    val static = sum(fixed, variable.map { it.static })
    val perValue = sum(fixed, variable.map { it.perValue })
    return WireRange(static, bounded, perValueFun(messageType, perValue))
}

private fun sum(
    fixed: Int,
    terms: List<CodeBlock>,
): CodeBlock {
    val all = if (fixed > 0) listOf(exactBytes(fixed)) + terms else terms
    return all.joinToCode(" + ")
}

private fun List<CodeBlock>.joinToCode(separator: String): CodeBlock {
    val code = CodeBlock.builder()
    forEachIndexed { index, term ->
        if (index > 0) code.add(separator)
        code.add("%L", term)
    }
    return code.build()
}

private fun perValueFun(
    messageType: TypeName,
    expression: CodeBlock,
): FunSpec =
    FunSpec
        .builder("wireSize")
        .addModifiers(KModifier.OVERRIDE)
        .addParameter("value", messageType)
        .addParameter("context", ENCODE_CONTEXT_CN)
        .returns(WIRE_SIZE_CN)
        .addStatement("return %L", expression)
        .build()

/** `size.repeated(count, count)` over the element's range. */
private fun repeated(
    element: CodeBlock,
    countExpression: String,
): CodeBlock = CodeBlock.of("%L.repeated(%L, %L)", element, countExpression, countExpression)

private fun fieldPart(
    field: FieldSpec,
    sizes: SizeGraph,
    self: ClassName,
): SizePart {
    val value = "value.${field.name}"
    return when (field) {
        is FieldSpec.FixedSize -> SizePart.Fixed(field.wireBytes)
        is FieldSpec.EnumScalar ->
            SizePart.Variable(
                static = CodeBlock.of("%T.wireSize", UNSIGNED_VARINT_CODEC_CN),
                bounded = true,
                perValue =
                    CodeBlock.of(
                        "%T.exact(%T.encodedLength(%L.ordinal.toUInt()).%M)",
                        WIRE_SIZE_CN,
                        UNSIGNED_VARINT_CODEC_CN,
                        value,
                        BYTES_MN,
                    ),
            )
        is FieldSpec.LengthPrefixedMessage ->
            prefixed(field.prefixWidth, codecPart(CodecRef(field.messageType, field.codecType), value, sizes, self))
        is FieldSpec.LengthFromMessage, is FieldSpec.LengthFromString, is FieldSpec.LengthFromList ->
            sizedBySibling(field)
        is FieldSpec.LengthPrefixedString ->
            prefixed(field.prefixWidth, stringBody(field.prefixWidth, value, field.valueClass, field.textPolicy))
        is FieldSpec.RemainingBytesString ->
            SizePart.Variable(unbounded(), false, textRange(value, field.valueClass, field.textPolicy))
        is FieldSpec.ProtocolMessageScalar ->
            codecPart(CodecRef(field.fieldType, field.codecType), value, sizes, self)
        is FieldSpec.UseCodecScalar -> codecPart(CodecRef(null, field.codecType), value, sizes, self)
        is FieldSpec.DeferredPayload -> deferredPayload(field, value, sizes, self)
        is FieldSpec.LengthPrefixedUseCodecList -> listPart(field.spec, value, sizes, self)
        is FieldSpec.LengthPrefixedUseCodecPayload ->
            prefixed(field.prefixWidth, codecPart(CodecRef(null, field.payloadCodecType), value, sizes, self))
        is FieldSpec.RemainingBytesProtocolMessageList ->
            elementsPart(CodecRef(field.elementClassName, field.elementCodecClassName), value, countPrefix = false, sizes, self)
        is FieldSpec.CountPrefixedProtocolMessageList ->
            elementsPart(CodecRef(field.elementClassName, field.elementCodecClassName), value, countPrefix = true, sizes, self)
        is FieldSpec.Conditional -> conditional(field, value, sizes, self)
    }
}

/** A fixed-width length prefix followed by [body]; the prefix joins the message's fixed bytes. */
private fun prefixed(
    prefixWidth: Int,
    body: SizePart.Variable,
): SizePart.Variable = SizePart.Variable(body.static, body.bounded, body.perValue, prefixBytes = body.prefixBytes + prefixWidth)

/** This part with its prefix written out as a term, for a part nested inside an optional field. */
private fun SizePart.Variable.withPrefixInline(): SizePart.Variable =
    if (prefixBytes == 0) {
        this
    } else {
        SizePart.Variable(
            static = CodeBlock.of("%L + %L", exactBytes(prefixBytes), static),
            bounded = bounded,
            perValue = CodeBlock.of("%L + %L", exactBytes(prefixBytes), perValue),
        )
    }

/** A field the sibling length decides: the sibling's value is the byte count; the range of the type is open. */
private fun sizedBySibling(field: FieldSpec): SizePart.Variable {
    val source =
        when (field) {
            is FieldSpec.LengthFromMessage -> field.source
            is FieldSpec.LengthFromString -> field.source
            is FieldSpec.LengthFromList -> field.source
            else -> error("not a sibling-sized field: ${field.name}")
        }
    return SizePart.Variable(
        unbounded(),
        false,
        CodeBlock.of("%T.exact(%L.%M)", WIRE_SIZE_CN, source.encodeAccessor(), BYTES_MN),
    )
}

/** A codec's own range for the type, and for one value what that codec says of the value. */
private fun codecPart(
    ref: CodecRef,
    accessor: String,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable {
    val (static, bounded) = sizes.staticOf(ref, self)
    return SizePart.Variable(static, bounded, CodeBlock.of("%T.wireSize(%L, context)", ref.codec, accessor))
}

/** A string behind a prefix of [prefixWidth] bytes: the body is at most what the prefix counts, and by the policy's CharWidth for a value. */
private fun stringBody(
    prefixWidth: Int,
    accessor: String,
    valueClass: ValueClassStringWrapper?,
    policy: TextPolicyRef,
): SizePart.Variable {
    val maxBody = if (prefixWidth >= SMALL_PREFIX_LIMIT) null else (1 shl (prefixWidth * Byte.SIZE_BITS)) - 1
    val static =
        if (maxBody == null) {
            unbounded()
        } else {
            CodeBlock.of("%T.atMost(%L.%M)", WIRE_SIZE_CN, maxBody, BYTES_MN)
        }
    return SizePart.Variable(static, maxBody != null, textRange(accessor, valueClass, policy))
}

/** A prefix this wide counts more than one field can hold (256 MiB), so a string behind it has no maximum. */
private const val SMALL_PREFIX_LIMIT = 4

private fun textRange(
    accessor: String,
    valueClass: ValueClassStringWrapper?,
    policy: TextPolicyRef,
): CodeBlock {
    val chars = if (valueClass != null) "$accessor.${valueClass.innerPropertyName}.length" else "$accessor.length"
    return CodeBlock.of("%T.text(%L, %L)", WIRE_SIZE_CN, chars, staticTextPolicyExpr(policy))
}

private fun deferredPayload(
    field: FieldSpec.DeferredPayload,
    accessor: String,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable =
    when (val source = field.source) {
        is PayloadCodecSource.UserCodecObject -> codecPart(CodecRef(null, source.codecType), accessor, sizes, self)
        is PayloadCodecSource.ConstructorInjected ->
            SizePart.Variable(
                static = CodeBlock.of("%L.wireSize", source.parameterName),
                bounded = false,
                perValue = CodeBlock.of("%L.wireSize(%L, context)", source.parameterName, accessor),
            )
    }

/** A list behind a codec-written length prefix: the prefix codec's range, then the elements, any number of them. */
private fun listPart(
    spec: LengthPrefixedListSpec,
    accessor: String,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable {
    val (element, _) = sizes.staticOf(CodecRef(spec.elementClassName, spec.elementCodecClassName), self)
    return SizePart.Variable(
        static = CodeBlock.of("%T.wireSize + %L.repeatedAtLeast(0)", spec.codecType, element),
        bounded = false,
        perValue = CodeBlock.of("%T.%M(%L, context)", spec.codecType, SIZE_BEHIND_PREFIX_MN, repeated(element, "$accessor.size")),
    )
}

/** A list of messages, with a varint count first when [countPrefix]: the element range times however many there are. */
private fun elementsPart(
    ref: CodecRef,
    accessor: String,
    countPrefix: Boolean,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable {
    val (element, _) = sizes.staticOf(ref, self)
    val body = repeated(element, "$accessor.size")
    if (!countPrefix) return SizePart.Variable(CodeBlock.of("%L.repeatedAtLeast(0)", element), false, body)
    return SizePart.Variable(
        static = CodeBlock.of("%T.wireSize + %L.repeatedAtLeast(0)", UNSIGNED_VARINT_CODEC_CN, element),
        bounded = false,
        perValue =
            CodeBlock.of(
                "%T.exact(%T.encodedLength(%L.size.toUInt()).%M) + %L",
                WIRE_SIZE_CN,
                UNSIGNED_VARINT_CODEC_CN,
                accessor,
                BYTES_MN,
                body,
            ),
    )
}

/** An optional field: absent it is nothing, present it is the inner shape, so the type's range is `inner or exact(0)`. */
private fun conditional(
    field: FieldSpec.Conditional,
    accessor: String,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable {
    val inner = innerPart(field.inner, "__present", sizes, self).withPrefixInline()
    val absent = CodeBlock.of("%T.exact(0.%M)", WIRE_SIZE_CN, BYTES_MN)
    val present = inner.perValue
    return SizePart.Variable(
        static = CodeBlock.of("(%L).or(%L)", inner.static, absent),
        bounded = inner.bounded,
        perValue = CodeBlock.of("%L.let { __present -> if (__present == null) %L else %L }", accessor, absent, present),
    )
}

private fun innerPart(
    inner: ConditionalInner,
    accessor: String,
    sizes: SizeGraph,
    self: ClassName,
): SizePart.Variable =
    when (inner) {
        is ConditionalInner.Scalar -> fixedVariable(inner.kind.width)
        is ConditionalInner.ValueClassScalar -> fixedVariable(inner.innerKind.width)
        is ConditionalInner.LengthPrefixedString ->
            prefixed(inner.prefixWidth, stringBody(inner.prefixWidth, accessor, inner.valueClass, inner.textPolicy))
        is ConditionalInner.LengthPrefixedUseCodecList -> listPart(inner.spec, accessor, sizes, self)
        is ConditionalInner.LengthPrefixedUseCodecPayload ->
            prefixed(inner.prefixWidth, codecPart(CodecRef(null, inner.payloadCodecType), accessor, sizes, self))
        is ConditionalInner.UseCodecScalar -> codecPart(CodecRef(null, inner.codecType), accessor, sizes, self)
        is ConditionalInner.ProtocolMessageScalar ->
            codecPart(CodecRef(inner.fieldType, inner.codecType), accessor, sizes, self)
    }

private fun fixedVariable(bytes: Int): SizePart.Variable = SizePart.Variable(exactBytes(bytes), true, exactBytes(bytes))

/** The range of a sealed dispatcher: its variants' ranges with `or`, plus the discriminator byte it writes itself. */
internal fun buildDispatchWireRange(
    shape: DispatchShape,
    sizes: SizeGraph,
): WireRange = dispatchRange(shape, sizes, ClassName(shape.packageName, shape.codecSimpleName))

private fun dispatchRange(
    shape: DispatchShape,
    sizes: SizeGraph,
    self: ClassName,
): WireRange {
    val parentType = shape.parentTypeRef()
    val consumed = shape.discriminator.ownership == DiscriminatorOwnership.ConsumedByDispatcher
    val statics = mutableListOf<CodeBlock>()
    var bounded = true
    for (variant in shape.variants) {
        val (static, variantBounded) =
            when (variant.codecRef) {
                VariantCodecRef.StaticObject -> sizes.staticOf(CodecRef(variant.className, variant.codecClassName), self)
                is VariantCodecRef.GenericInstance -> CodeBlock.of("%L.wireSize", variant.codecReceiver()) to false
            }
        statics += static
        bounded = bounded && variantBounded
    }
    val choice =
        if (statics.isEmpty()) {
            exactBytes(0)
        } else {
            statics.drop(1).fold(statics.first()) { acc, next -> CodeBlock.of("%L.or(%L)", acc, next) }
        }
    val static = if (consumed) CodeBlock.of("%L + %L", exactBytes(1), choice) else choice
    return WireRange(static, bounded, dispatchPerValueFun(shape, parentType, consumed))
}

private fun dispatchPerValueFun(
    shape: DispatchShape,
    parentType: TypeName,
    consumed: Boolean,
): FunSpec {
    val body = CodeBlock.builder()
    val generic = shape.variants.any { it.codecRef is VariantCodecRef.GenericInstance }
    if (generic) body.add("@Suppress(%S)\n", "UNCHECKED_CAST")
    body.beginControlFlow("return when (value)")
    for (variant in shape.variants) {
        val branchType = variant.branchTypeName(shape.genericity)
        val call =
            if (variant.codecRef is VariantCodecRef.GenericInstance) {
                CodeBlock.of("%L.wireSize(value as %T, context)", variant.codecReceiver(), variant.typedRef(shape.genericity))
            } else {
                CodeBlock.of("%L.wireSize(value, context)", variant.codecReceiver())
            }
        if (consumed) {
            body.addStatement("is %T -> %L + %L", branchType, exactBytes(1), call)
        } else {
            body.addStatement("is %T -> %L", branchType, call)
        }
    }
    body.endControlFlow()
    return FunSpec
        .builder("wireSize")
        .addModifiers(KModifier.OVERRIDE)
        .addParameter("value", parentType)
        .addParameter("context", ENCODE_CONTEXT_CN)
        .returns(WIRE_SIZE_CN)
        .addCode(body.build())
        .build()
}
