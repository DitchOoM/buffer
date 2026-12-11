package com.ditchoom.buffer.codec.processor

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName

/*
 * CodecEmitterWireSize — the codec's `sizeHint(value, context)` override, the
 * starting-capacity guess `encodeToPlatformBuffer` consults when `wireSize` is
 * not exact. The size RANGE itself is emitted by CodecWireRange.kt.
 */

/**
 * Emit the codec's `sizeHint(value, context): Int` override — the O(field
 * count) lower-bound starting-capacity guess `encodeToPlatformBuffer`
 * consults when `wireSize` reports BackPatch. Fixed widths and prefix widths
 * fold into a compile-time constant; each string field contributes
 * `accessor.length` (exact for ASCII content, a ≥⅓ lower bound for any
 * UTF-8); nested messages and list elements contribute their own codec's
 * `sizeHint`. Fields with no cheap bound (`@When` conditionals, opaque
 * `@UseCodec` bodies) contribute 0 — under-hinting just falls back to the
 * grow-and-retry behavior the hint replaces.
 *
 * Emitted for EVERY codec (all-fixed shapes get a constant) so parents'
 * nested-field contributions never fall back to the interface default.
 */
internal fun buildSizeHintFun(
    shape: CodecShape,
    messageType: TypeName = shape.messageClassName,
): FunSpec {
    val builder =
        FunSpec
            .builder("sizeHint")
            .addModifiers(KModifier.OVERRIDE)
            .addParameter("value", messageType)
            .addParameter("context", ENCODE_CONTEXT_CN)
            .returns(INT)
    appendSizeHintBody(builder, collectSizeHintPlan(shape))
    return builder.build()
}

/** The three ingredient kinds a generated `sizeHint` body sums. */
private class SizeHintPlan(
    initialConst: Int,
) {
    var constHint: Int = initialConst
    val dynamicTerms = mutableListOf<CodeBlock>()
    val elementLoops = mutableListOf<Pair<String, TypeName>>()
}

/** Walk the shape's fields into constant / per-value / per-element hint terms. */
private fun collectSizeHintPlan(shape: CodecShape): SizeHintPlan {
    val plan = SizeHintPlan(singletonDiscriminatorHintBytes(shape))
    for (field in shape.fields) {
        plan.addString(field) || plan.addStructural(field)
    }
    return plan
}

private fun singletonDiscriminatorHintBytes(shape: CodecShape): Int =
    ((shape.singletonDispatchDiscriminator?.wireWidth ?: WireWidth.Zero) as? WireWidth.Fixed)?.bytes ?: 0

/** String-shaped contributions: prefix constants + `accessor.length` terms. Returns false when not string-shaped. */
private fun SizeHintPlan.addString(field: FieldSpec): Boolean {
    when (field) {
        is FieldSpec.LengthPrefixedString -> {
            constHint += field.prefixWidth
            dynamicTerms += stringLengthTerm(field.name, field.valueClass)
        }
        is FieldSpec.RemainingBytesString ->
            dynamicTerms += stringLengthTerm(field.name, field.valueClass)
        is FieldSpec.LengthFromString ->
            dynamicTerms += stringLengthTerm(field.name, field.valueClass)
        else -> return false
    }
    return true
}

/** Structural contributions: nested-message hints, element loops, fixed widths. */
private fun SizeHintPlan.addStructural(field: FieldSpec): Boolean {
    when (field) {
        is FieldSpec.ProtocolMessageScalar ->
            dynamicTerms += CodeBlock.of("%T.sizeHint(value.%L, context)", field.codecType, field.name)
        is FieldSpec.LengthPrefixedMessage -> {
            constHint += field.prefixWidth
            dynamicTerms += CodeBlock.of("%T.sizeHint(value.%L, context)", field.codecType, field.name)
        }
        is FieldSpec.CountPrefixedProtocolMessageList -> {
            constHint += 1 // minimum varint(count) width
            elementLoops += field.name to field.elementCodecClassName
        }
        is FieldSpec.RemainingBytesProtocolMessageList ->
            elementLoops += field.name to field.elementCodecClassName
        is FieldSpec.EnumScalar -> constHint += 1 // minimum ordinal-varint width
        is FieldSpec.LengthPrefixedUseCodecPayload -> constHint += field.prefixWidth
        is FieldSpec.FixedSize -> constHint += (field.wireWidth as? WireWidth.Fixed)?.bytes ?: 0
        else -> {} // Conditional / opaque @UseCodec shapes: no cheap bound
    }
    return true
}

/** Render the plan: constant-only, single-expression sum, or loop-accumulate. */
private fun appendSizeHintBody(
    builder: FunSpec.Builder,
    plan: SizeHintPlan,
) {
    val base =
        if (plan.elementLoops.isEmpty()) {
            CodeBlock.of("%L", plan.constHint)
        } else {
            builder.addStatement("var __hint = %L", plan.constHint)
            for ((listName, elementCodec) in plan.elementLoops) {
                builder.beginControlFlow("for (__elem in value.%L)", listName)
                builder.addStatement("__hint += %T.sizeHint(__elem, context)", elementCodec)
                builder.endControlFlow()
            }
            CodeBlock.of("__hint")
        }
    val sum = CodeBlock.builder().add(base)
    plan.dynamicTerms.forEach { sum.add(" + %L", it) }
    builder.addStatement("return %L", sum.build())
}

private fun stringLengthTerm(
    fieldName: String,
    valueClass: ValueClassStringWrapper?,
): CodeBlock =
    if (valueClass != null) {
        CodeBlock.of("value.%L.%L.length", fieldName, valueClass.innerPropertyName)
    } else {
        CodeBlock.of("value.%L.length", fieldName)
    }
