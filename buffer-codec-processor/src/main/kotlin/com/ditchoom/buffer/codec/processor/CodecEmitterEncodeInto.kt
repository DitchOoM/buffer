package com.ditchoom.buffer.codec.processor

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeName

/*
 * Size-first `encodeInto(buffer, value, context)` for `@FramedBy` codecs.
 *
 * The generator decides per codec, from each body field's kind, how the frame learns its size
 * before its first byte:
 * - every part's size is known before writing it (fixed widths, text sized by its policy, codecs
 *   that report WireSize.exact): sum the sizes, write the header and the frame prefix, then the
 *   body straight into the caller's buffer — no scratch buffer, no back-patch, no move;
 * - a part whose size only writing reveals (a list, or a codec reporting WireSize.Unknown at run
 *   time) is encoded ahead into a StagedParts chain, then copied into the frame in order.
 *
 * Codecs with codec-sized parts get both: `encodeInto` runs the direct path and hands the whole
 * message to a private `encodeIntoStaged` the moment a part reports Unknown. Codecs with a part
 * that is never sized up front get only the staged body.
 */

internal val STAGED_PARTS_CN = ClassName("com.ditchoom.buffer.codec", "StagedParts")
internal val ENCODED_SIZE_MISMATCH_CN = ClassName("com.ditchoom.buffer.codec", "EncodedSizeMismatchException")
internal val LENGTH_PREFIX_OVERFLOW_CN = ClassName("com.ditchoom.buffer.codec", "LengthPrefixOverflowException")
internal val WHEN_FIELD_MISSING_CN = ClassName("com.ditchoom.buffer.codec", "WhenFieldMissingException")

private const val STAGED_FUN = "encodeIntoStaged"
private const val STAGED_LOCAL = "__staged"

/** A length prefix of a body part, written from the part's known size. */
private sealed interface IntoPrefix {
    data object None : IntoPrefix

    data class Fixed(
        val width: Int,
        val order: Endianness,
    ) : IntoPrefix
}

/** How the size-first encode sizes and writes one body field. */
private sealed interface IntoPart {
    val field: FieldSpec

    /** A generation-time constant size; written by the shared field emitter. */
    data class Constant(
        override val field: FieldSpec,
        val bytes: Int,
    ) : IntoPart

    /** Sized by [size] at run time; written by the shared field emitter. */
    data class Measured(
        override val field: FieldSpec,
        val size: CodeBlock,
    ) : IntoPart

    /** Text sized by its policy, behind [prefix]. [accessor] reads the String from `value`. */
    data class Text(
        override val field: FieldSpec,
        val accessor: String,
        val prefix: IntoPrefix,
        val policy: TextPolicyRef,
    ) : IntoPart

    /** A value sized by [codec]'s wireSize, behind [prefix]. */
    data class Coded(
        override val field: FieldSpec,
        val codec: CodeBlock,
        val accessor: String,
        val prefix: IntoPrefix,
    ) : IntoPart

    /** A `@When` field whose present value is sized and written as [inner] (Text or Coded). */
    data class Conditional(
        override val field: FieldSpec.Conditional,
        val inner: IntoPart,
    ) : IntoPart

    /** No size before writing: the whole field is encoded ahead into a staged chain. */
    data class Staged(
        override val field: FieldSpec,
    ) : IntoPart
}

/** Which body the emitter is writing: the direct one, or the one that stages every coded part. */
private enum class IntoMode { Direct, Staging }

/** The field emitters of [CodecEmitter] the size-first body reuses for fields it writes unchanged. */
internal class IntoFieldWriters(
    val one: (CodeBlock.Builder, FieldSpec) -> Unit,
    val run: (CodeBlock.Builder, List<FieldSpec>) -> Unit,
)

/**
 * `encodeInto` (and, when a part can be staged, the private `encodeIntoStaged`) for a framed
 * codec whose header field is [afterField] and whose framing codec is [framingCodec].
 */
internal fun buildFramedByEncodeIntoFuns(
    shape: CodecShape,
    framingCodec: ClassName,
    afterField: FieldSpec?,
    writers: IntoFieldWriters,
    messageType: TypeName = shape.messageClassName,
): List<FunSpec> {
    val parts = shape.fields.filter { it !== afterField }.map(::intoPart)
    val staged = parts.any { it.stagedOnly() }
    val coded = parts.any { it.coded() }
    val frame = IntoFrame(shape, framingCodec, afterField, parts, writers)
    val entry =
        FunSpec
            .builder("encodeInto")
            .addKdoc(
                "Writes `[header][length][body]` at [buffer]'s position: every part is sized first, so the " +
                    "frame is written once, in place.",
            ).addParameter("buffer", WRITE_BUFFER_CN)
            .addParameter("value", messageType)
            .addParameter("context", ENCODE_CONTEXT_CN)
    if (staged) {
        // A part is never sized up front: the staged body is the only one.
        return listOf(entry.suppressShadowing().addCode(frame.body(IntoMode.Staging)).build())
    }
    entry.addCode(frame.body(IntoMode.Direct))
    if (!coded) return listOf(entry.build())
    val fallback =
        FunSpec
            .builder(STAGED_FUN)
            .addModifiers(KModifier.PRIVATE)
            .suppressShadowing()
            .addParameter("buffer", WRITE_BUFFER_CN)
            .addParameter("value", messageType)
            .addParameter("context", ENCODE_CONTEXT_CN)
            .addCode(frame.body(IntoMode.Staging))
            .build()
    return listOf(entry.build(), fallback)
}

// A staged field re-runs its field emitter against the chain under the name `buffer`.
private fun FunSpec.Builder.suppressShadowing(): FunSpec.Builder =
    addAnnotation(AnnotationSpec.builder(Suppress::class).addMember("%S", "NAME_SHADOWING").build())

private fun IntoPart.stagedOnly(): Boolean =
    when (this) {
        is IntoPart.Staged -> true
        is IntoPart.Conditional -> inner.stagedOnly()
        else -> false
    }

private fun IntoPart.coded(): Boolean =
    when (this) {
        is IntoPart.Coded -> true
        is IntoPart.Conditional -> inner.coded()
        else -> false
    }

private fun valueAccessor(
    base: String,
    wrapper: ValueClassStringWrapper?,
): String = if (wrapper != null) "$base.${wrapper.innerPropertyName}" else base

private fun intoPart(field: FieldSpec): IntoPart =
    when (field) {
        is FieldSpec.FixedSize -> IntoPart.Constant(field, field.wireBytes)
        is FieldSpec.EnumScalar ->
            IntoPart.Measured(
                field,
                CodeBlock.of("%T.encodedLength(value.%L.ordinal.toUInt())", UNSIGNED_VARINT_CODEC_CN, field.name),
            )
        is FieldSpec.LengthPrefixedString ->
            IntoPart.Text(
                field,
                valueAccessor("value.${field.name}", field.valueClass),
                IntoPrefix.Fixed(field.prefixWidth, field.prefixWireOrder),
                field.textPolicy,
            )
        is FieldSpec.RemainingBytesString ->
            IntoPart.Text(field, valueAccessor("value.${field.name}", field.valueClass), IntoPrefix.None, field.textPolicy)
        is FieldSpec.LengthFromString ->
            IntoPart.Text(field, valueAccessor("value.${field.name}", field.valueClass), IntoPrefix.None, field.textPolicy)
        is FieldSpec.UseCodecScalar ->
            IntoPart.Coded(field, CodeBlock.of("%T", field.codecType), "value.${field.name}", IntoPrefix.None)
        is FieldSpec.ProtocolMessageScalar ->
            IntoPart.Coded(field, CodeBlock.of("%T", field.codecType), "value.${field.name}", IntoPrefix.None)
        is FieldSpec.DeferredPayload ->
            IntoPart.Coded(field, field.source.codecReceiver(), "value.${field.name}", IntoPrefix.None)
        is FieldSpec.LengthPrefixedUseCodecPayload ->
            IntoPart.Coded(
                field,
                CodeBlock.of("%T", field.payloadCodecType),
                "value.${field.name}",
                IntoPrefix.Fixed(field.prefixWidth, field.prefixWireOrder),
            )
        is FieldSpec.LengthPrefixedMessage ->
            IntoPart.Coded(
                field,
                CodeBlock.of("%T", field.codecType),
                "value.${field.name}",
                IntoPrefix.Fixed(field.prefixWidth, field.prefixWireOrder),
            )
        is FieldSpec.Conditional -> conditionalPart(field)
        is FieldSpec.LengthFromList,
        is FieldSpec.LengthFromMessage,
        is FieldSpec.RemainingBytesProtocolMessageList,
        is FieldSpec.CountPrefixedProtocolMessageList,
        is FieldSpec.LengthPrefixedUseCodecList,
        -> IntoPart.Staged(field)
    }

private fun conditionalPart(field: FieldSpec.Conditional): IntoPart {
    val local = "${field.name}Value"
    val inner: IntoPart =
        when (val i = field.inner) {
            // Fixed-width when present: the shared emitter writes it, null check included.
            is ConditionalInner.Scalar -> return IntoPart.Measured(field, conditionalWidth(field, i.kind.width))
            is ConditionalInner.ValueClassScalar ->
                return IntoPart.Measured(field, conditionalWidth(field, i.innerKind.width))
            is ConditionalInner.LengthPrefixedUseCodecList -> return IntoPart.Staged(field)
            is ConditionalInner.LengthPrefixedString ->
                IntoPart.Text(
                    field,
                    valueAccessor(local, i.valueClass),
                    IntoPrefix.Fixed(i.prefixWidth, i.prefixWireOrder),
                    i.textPolicy,
                )
            is ConditionalInner.LengthPrefixedUseCodecPayload ->
                IntoPart.Coded(
                    field,
                    CodeBlock.of("%T", i.payloadCodecType),
                    local,
                    IntoPrefix.Fixed(i.prefixWidth, i.prefixWireOrder),
                )
            is ConditionalInner.UseCodecScalar -> IntoPart.Coded(field, CodeBlock.of("%T", i.codecType), local, IntoPrefix.None)
            is ConditionalInner.ProtocolMessageScalar ->
                IntoPart.Coded(field, CodeBlock.of("%T", i.codecType), local, IntoPrefix.None)
        }
    return IntoPart.Conditional(field, inner)
}

private fun conditionalWidth(
    field: FieldSpec.Conditional,
    width: Int,
): CodeBlock = CodeBlock.of("(if (%L) %L else 0)", encodeConditionAccessor(field.condition, field.name), width)

private class IntoFrame(
    val shape: CodecShape,
    val framingCodec: ClassName,
    val afterField: FieldSpec?,
    val parts: List<IntoPart>,
    val writers: IntoFieldWriters,
) {
    fun body(mode: IntoMode): CodeBlock {
        val body = CodeBlock.builder()
        if (mode == IntoMode.Staging) {
            body.addStatement("val %L = %T.acquire()", STAGED_LOCAL, STAGED_PARTS_CN)
            body.beginControlFlow("try")
        }
        var constant = 0
        val terms = mutableListOf<String>()
        for (part in parts) {
            when (part) {
                is IntoPart.Constant -> constant += part.bytes
                else -> terms += appendSize(body, part, mode)
            }
        }
        body.addStatement("val __bodyBytes = %L", (listOf(constant.toString()) + terms).joinToString(" + "))
        if (afterField != null) writers.one(body, afterField)
        body.addStatement("%T.encode(buffer, __bodyBytes.toUInt(), context)", framingCodec)
        body.addStatement("val __bodyStart = buffer.position()")
        appendWrites(body, mode)
        body.addStatement("val __written = buffer.position() - __bodyStart")
        body.addStatement(
            "if (__written != __bodyBytes) throw %T(%S, (__bodyBytes).$BYTES_PROP, (__written).$BYTES_PROP)",
            ENCODED_SIZE_MISMATCH_CN,
            "${shape.ownerSimpleName}.@FramedBy",
        )
        if (mode == IntoMode.Staging) {
            body.nextControlFlow("finally")
            body.addStatement("%L.release()", STAGED_LOCAL)
            body.endControlFlow()
        }
        return body.build()
    }

    // Emits the statements that size [part]; returns the local holding its byte count.
    private fun appendSize(
        body: CodeBlock.Builder,
        part: IntoPart,
        mode: IntoMode,
    ): String {
        val bytes = bytesLocal(part.field)
        when (part) {
            is IntoPart.Constant -> error("constant parts are summed, not sized")
            is IntoPart.Measured -> body.addStatement("val %L = %L", bytes, part.size)
            is IntoPart.Staged ->
                body
                    .beginControlFlow("val %L = %L.stage(buffer.byteOrder) { buffer ->", bytes, STAGED_LOCAL)
                    .also { writers.one(it, part.field) }
                    .endControlFlow()
            is IntoPart.Text, is IntoPart.Coded -> body.addStatement("val %L = %L", bytes, sizeExpr(body, part, mode))
            is IntoPart.Conditional -> {
                val field = part.field
                body.beginControlFlow("val %L = if (%L)", bytes, encodeConditionAccessor(field.condition, field.name))
                appendPresentLocal(body, field)
                body.addStatement("%L", sizeExpr(body, part.inner, mode))
                body.nextControlFlow("else")
                body.addStatement("0")
                body.endControlFlow()
            }
        }
        return bytes
    }

    // Emits what sizing a Text or Coded part takes; returns the expression for its bytes, prefix included.
    private fun sizeExpr(
        body: CodeBlock.Builder,
        part: IntoPart,
        mode: IntoMode,
    ): String {
        val content = "__${part.field.name}Content"
        val prefix: IntoPrefix
        when (part) {
            is IntoPart.Text -> {
                prefix = part.prefix
                body.addStatement("val %L = %L.size(%L)", content, textPolicyExpr(part.policy), part.accessor)
            }
            is IntoPart.Coded -> {
                prefix = part.prefix
                when (mode) {
                    IntoMode.Direct -> {
                        body.addStatement(
                            "val %L = %L.wireSize(%L, context).exactBytesOrElse { return %L(buffer, value, context) }",
                            content,
                            part.codec,
                            part.accessor,
                            STAGED_FUN,
                        )
                    }
                    IntoMode.Staging ->
                        body.addStatement(
                            "val %L = %L.stage(%L, %L, context, buffer.byteOrder)",
                            content,
                            STAGED_LOCAL,
                            part.codec,
                            part.accessor,
                        )
                }
            }
            else -> error("only text and coded parts have a size expression")
        }
        return when (prefix) {
            IntoPrefix.None -> content
            is IntoPrefix.Fixed -> {
                if (prefix.width < Int.SIZE_BYTES) {
                    val max = (1L shl (prefix.width * Byte.SIZE_BITS)) - 1
                    body.addStatement(
                        "if (%L > %L) throw %T(%S, (%L).$BYTES_PROP, (%LL).$BYTES_PROP)",
                        content,
                        max,
                        LENGTH_PREFIX_OVERFLOW_CN,
                        "${shape.ownerSimpleName}.${part.field.name}",
                        content,
                        max,
                    )
                }
                "${prefix.width} + $content"
            }
        }
    }

    private fun appendPresentLocal(
        body: CodeBlock.Builder,
        field: FieldSpec.Conditional,
    ) {
        body.addStatement(
            "val %L = value.%L ?: throw %T(%S, %S)",
            "${field.name}Value",
            field.name,
            WHEN_FIELD_MISSING_CN,
            "${field.ownerSimpleName}.${field.name}",
            conditionExpressionLiteral(field.condition),
        )
    }

    // Writes the body in field order. Runs of fields the shared emitters write unchanged go
    // through them together, so adjacent scalars still batch into one wide write.
    private fun appendWrites(
        body: CodeBlock.Builder,
        mode: IntoMode,
    ) {
        val run = mutableListOf<FieldSpec>()

        fun flush() {
            if (run.isNotEmpty()) writers.run(body, run.toList())
            run.clear()
        }
        for (part in parts) {
            when (part) {
                is IntoPart.Constant, is IntoPart.Measured -> run += part.field
                is IntoPart.Staged -> {
                    flush()
                    body.addStatement("%L.writeNext(buffer)", STAGED_LOCAL)
                }
                is IntoPart.Text, is IntoPart.Coded -> {
                    flush()
                    appendWrite(body, part, bytesLocal(part.field), mode)
                }
                is IntoPart.Conditional -> {
                    flush()
                    val field = part.field
                    body.beginControlFlow("if (%L)", encodeConditionAccessor(field.condition, field.name))
                    appendPresentLocal(body, field)
                    appendWrite(body, part.inner, bytesLocal(field), mode)
                    body.endControlFlow()
                }
            }
        }
        flush()
    }

    private fun appendWrite(
        body: CodeBlock.Builder,
        part: IntoPart,
        bytes: String,
        mode: IntoMode,
    ) {
        val prefix =
            when (part) {
                is IntoPart.Text -> part.prefix
                is IntoPart.Coded -> part.prefix
                else -> error("only text and coded parts are written here")
            }
        if (prefix is IntoPrefix.Fixed) {
            val prefixLocal = "__${part.field.name}Prefix"
            body.addStatement("val %L = (%L - %L).toUInt()", prefixLocal, bytes, prefix.width)
            appendBufferPrefixEncode(body, prefixLocal, prefix.width, prefix.order)
        }
        when (part) {
            is IntoPart.Text -> body.addStatement("buffer.writeText(%L, %L)", part.accessor, textPolicyExpr(part.policy))
            is IntoPart.Coded ->
                when (mode) {
                    IntoMode.Direct -> body.addStatement("%L.encode(buffer, %L, context)", part.codec, part.accessor)
                    IntoMode.Staging -> body.addStatement("%L.writeNext(buffer)", STAGED_LOCAL)
                }
            else -> error("only text and coded parts are written here")
        }
    }

    private fun bytesLocal(field: FieldSpec): String = "__${field.name}Bytes"
}
