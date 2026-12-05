package com.ditchoom.buffer.codec.processor

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.TypeSpec

/*
 * The context's text policy is read once per generated function: every text read or write names
 * the local [TEXT_POLICY_LOCAL] (see textPolicyExpr), and [hoistTextPolicy] declares it at the top
 * of each function whose body uses it. A per-string `context[TextPolicyKey]` lookup cost a map
 * probe for every string field.
 */

internal const val TEXT_POLICY_LOCAL = "__textPolicy"

/** Declares [TEXT_POLICY_LOCAL] at the top of every function in this file that reads it. */
internal fun FileSpec.hoistTextPolicy(): FileSpec {
    val builder = toBuilder()
    builder.members.replaceAll { member -> if (member is TypeSpec) member.hoistTextPolicy() else member }
    return builder.build()
}

private fun TypeSpec.hoistTextPolicy(): TypeSpec {
    val builder = toBuilder()
    builder.funSpecs.replaceAll { it.hoistTextPolicy() }
    builder.typeSpecs.replaceAll { it.hoistTextPolicy() }
    return builder.build()
}

private fun FunSpec.hoistTextPolicy(): FunSpec {
    if (!body.toString().contains(TEXT_POLICY_LOCAL)) return this
    val declaration =
        CodeBlock
            .builder()
            .addStatement("val %L = context[%T] ?: %M", TEXT_POLICY_LOCAL, TEXT_POLICY_KEY_CN, DEFAULT_TEXT_POLICY_MN)
            .build()
    return toBuilder()
        .clearBody()
        .addCode(declaration)
        .addCode(body)
        .build()
}
