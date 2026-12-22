package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.getAllSuperTypes
import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSValueParameter
import com.google.devtools.ksp.symbol.Modifier
import com.squareup.kotlinpoet.ksp.toTypeName

private const val FROM_OUTSIDE_QNAME = "com.ditchoom.buffer.codec.annotations.FromOutside"
private val RESERVED_DECODE_NAMES = setOf("buffer", "context")

internal fun KSAnnotated.isFromOutside(): Boolean =
    annotations.any { ann ->
        ann.shortName.asString() == "FromOutside" &&
            ann.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == FROM_OUTSIDE_QNAME
    }

private fun KSClassDeclaration.isProtocolMessage(): Boolean =
    annotations.any { ann ->
        ann.shortName.asString() == "ProtocolMessage" &&
            ann.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == PROTOCOL_MESSAGE_QNAME
    }

/** The class a plain field of [param] holds when it is a non-null `@ProtocolMessage` data class, else null. */
private fun KSValueParameter.plainMessageDecl(): KSClassDeclaration? {
    val type = type.resolve()
    if (type.isError || type.isMarkedNullable) return null
    val decl = type.declaration as? KSClassDeclaration ?: return null
    return decl.takeIf { it.isProtocolMessage() && Modifier.DATA in it.modifiers }
}

/**
 * Every `@FromOutside` value a decode of [decl] needs: its own constructor parameters, then those of the
 * `@ProtocolMessage` data classes it holds as plain fields. The first of a repeated name wins; a clash of
 * types is reported by [FromOutsideValidator].
 */
internal fun outsideParamsOf(
    decl: KSClassDeclaration,
    seen: MutableSet<String> = mutableSetOf(),
): List<OutsideParam> {
    if (!seen.add(decl.qualifiedName?.asString() ?: decl.simpleName.asString())) return emptyList()
    val params = decl.primaryConstructor?.parameters ?: return emptyList()
    val own =
        params.filter { it.isFromOutside() }.mapNotNull { p ->
            p.name?.asString()?.let { OutsideParam(it, p.type.resolve().toTypeName()) }
        }
    val nested =
        params
            .filterNot { it.isFromOutside() }
            .mapNotNull { it.plainMessageDecl() }
            .flatMap { outsideParamsOf(it, seen) }
    return (own + nested).distinctBy { it.name }
}

/** Errors for `@FromOutside`, each at the parameter or class that needs changing. */
internal class FromOutsideValidator(
    private val logger: KSPLogger,
) {
    fun validate(owner: KSClassDeclaration) {
        val name = owner.qualifiedName?.asString() ?: owner.simpleName.asString()
        val params = owner.primaryConstructor?.parameters ?: return
        val own = params.filter { it.isFromOutside() }
        if (own.isNotEmpty()) {
            val userCodec = owner.useCodecAnnotations().firstOrNull()
            if (userCodec != null) logger.error(envelopeAdvice(owner, name, params, userCodec), owner)
            val why = unsupportedOwner(owner)
            if (why != null) {
                logger.error("$name has @FromOutside parameters, but $why", owner)
            }
        }
        for (p in own) validateOwn(name, p)
        val byName = mutableMapOf<String, OutsideParam>()
        for (p in own) p.name?.asString()?.let { byName[it] = OutsideParam(it, p.type.resolve().toTypeName()) }
        for (q in params.filterNot { it.isFromOutside() }) validateHeld(name, q, byName)
    }

    /** The way out, written with the user's own names: the outside values stay on an envelope, the body keeps its codec. */
    private fun envelopeAdvice(
        owner: KSClassDeclaration,
        name: String,
        params: List<KSValueParameter>,
        userCodec: com.google.devtools.ksp.symbol.KSAnnotation,
    ): String {
        val simple = owner.simpleName.asString()
        val codec = userCodec.codecClass()?.simpleName?.asString() ?: "YourCodec"

        fun KSValueParameter.line() = "${name()}: ${type.resolve().declaration.simpleName.asString()}"
        val outside = params.filter { it.isFromOutside() }
        val wire = params.filterNot { it.isFromOutside() }
        val outsideNames = outside.joinToString { it.name() }
        val body = simple + "Body"
        val envelope = outside.joinToString(", ") { "@FromOutside val " + it.line() } + ", @UseCodec($codec::class) val body: $body"
        return "$name has @FromOutside parameters ($outsideNames) and its own @UseCodec($codec): " +
            "that decoder reads the whole message from the bytes and cannot be given $outsideNames. " +
            "Keep the outside values on an envelope and let the body keep its codec: " +
            "make `$body(" + wire.joinToString { it.line() } + ")` the class $codec handles, and write " +
            "`@ProtocolMessage data class $simple($envelope)`."
    }

    private fun KSValueParameter.name(): String = name?.asString() ?: "_"

    private fun unsupportedOwner(owner: KSClassDeclaration): String? =
        when {
            owner.isValueClassDecl() -> "a value class is one value and has no room for another."
            owner.typeParameters.isNotEmpty() -> "a message with a payload type parameter cannot take outside values yet."
            owner.annotations.any { it.shortName.asString() == "FramedBy" } -> "a @FramedBy message cannot take outside values yet."
            owner.getAllSuperTypes().any { sup ->
                (sup.declaration as? KSClassDeclaration)?.let { Modifier.SEALED in it.modifiers && it.isProtocolMessage() } == true
            } -> "a sealed variant cannot take outside values yet: the dispatcher would have to pass them on to the right variant."
            else -> null
        }

    private fun validateOwn(
        owner: String,
        p: KSValueParameter,
    ) {
        val pn = p.name?.asString() ?: return
        val others =
            p.annotations
                .filter { !it.isFromOutsideAnnotation() }
                .map { it.shortName.asString() }
                .toList()
        if (others.isNotEmpty()) {
            logger.error(
                "@FromOutside $owner.$pn cannot also carry @${others.first()}: the codec neither writes nor reads it, " +
                    "so no wire annotation applies.",
                p,
            )
        }
        if (p.type.resolve().isMarkedNullable) {
            logger.error(
                "@FromOutside $owner.$pn is nullable. A missing value is not null: the caller must hand it in, " +
                    "so write `val $pn: ${p.type.resolve().declaration.simpleName.asString()}`.",
                p,
            )
        }
        if (p.hasDefault) {
            logger.error(
                "@FromOutside $owner.$pn has a default value. There is no default for a value the caller owns: " +
                    "remove `= ...`, and decode will require `$pn`.",
                p,
            )
        }
        if (pn in RESERVED_DECODE_NAMES) {
            logger.error(
                "@FromOutside $owner.$pn is named `$pn`, which is already a parameter of the generated decode. Rename it.",
                p,
            )
        }
    }

    private fun validateHeld(
        owner: String,
        q: KSValueParameter,
        known: MutableMap<String, OutsideParam>,
    ) {
        val qn = q.name?.asString() ?: return
        val type = q.type.resolve()
        if (type.isError) return
        // A list element, or a nullable or annotated field, is not a plain field.
        val element =
            (
                type.arguments
                    .firstOrNull()
                    ?.type
                    ?.resolve()
                    ?.declaration as? KSClassDeclaration
            )?.takeIf { type.arguments.isNotEmpty() }
        val heldDecl = (type.declaration as? KSClassDeclaration)?.takeIf { it.isProtocolMessage() } ?: element
        val held = heldDecl?.takeIf { it.isProtocolMessage() }?.let { outsideParamsOf(it) }.orEmpty()
        if (held.isEmpty()) return
        if (heldDecl != null && heldDecl.useCodecAnnotations().isNotEmpty()) {
            logger.error(
                "$owner.$qn holds ${heldDecl.simpleName.asString()}, which asks for outside values " +
                    "(${held.joinToString { it.name }}) but has its own @UseCodec: that decoder cannot be given them.",
                q,
            )
            return
        }
        val plain = q.plainMessageDecl() != null && q.annotations.none() && heldDecl === type.declaration
        if (!plain) {
            logger.error(
                "$owner.$qn holds ${heldDecl?.simpleName?.asString()}, which asks for outside values " +
                    "(${held.joinToString { it.name }}), so it can only be a plain, non-null field of a message: " +
                    "not a list element, not length-prefixed, not conditional, not a sealed parent. " +
                    "Hold it as a plain field, or move the outside values to this message.",
                q,
            )
            return
        }
        for (h in held) {
            val seen = known[h.name]
            if (seen != null && seen.type != h.type) {
                logger.error(
                    "$owner.$qn needs outside value `${h.name}: ${h.type}` but ${owner.substringAfterLast('.')} " +
                        "already has `${h.name}: ${seen.type}`. One name is one value: give them the same type or rename one.",
                    q,
                )
            }
            known.putIfAbsent(h.name, h)
        }
    }

    private fun com.google.devtools.ksp.symbol.KSAnnotation.isFromOutsideAnnotation(): Boolean =
        shortName.asString() == "FromOutside" &&
            annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == FROM_OUTSIDE_QNAME
}
