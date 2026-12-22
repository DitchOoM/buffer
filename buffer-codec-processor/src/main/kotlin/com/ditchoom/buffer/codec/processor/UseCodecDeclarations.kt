package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.processing.KSPLogger
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.google.devtools.ksp.symbol.KSTypeParameter
import com.google.devtools.ksp.symbol.KSValueParameter

private const val USE_CODEC_FQN = "com.ditchoom.buffer.codec.annotations.UseCodec"
private const val PROTOCOL_MESSAGE_FQN = "com.ditchoom.buffer.codec.annotations.ProtocolMessage"
private const val CODEC_FQN = "com.ditchoom.buffer.codec.Codec"
private val CODEC_FAMILY =
    setOf(
        CODEC_FQN,
        "com.ditchoom.buffer.codec.BoundingLengthCodec",
        "com.ditchoom.buffer.codec.VariableLengthCodec",
        "com.ditchoom.buffer.codec.ViewCodec",
    )

/** Every `@UseCodec` written on this declaration, in source order. */
fun KSAnnotated.useCodecAnnotations(): List<KSAnnotation> =
    annotations
        .filter { ann ->
            ann.shortName.asString() == "UseCodec" &&
                ann.annotationType
                    .resolve()
                    .declaration.qualifiedName
                    ?.asString() == USE_CODEC_FQN
        }.toList()

/**
 * The codec the field's TYPE names, or null. A field's own `@UseCodec` is closer and wins, so
 * callers look at the parameter first. Only a class counts: an interface's `@UseCodec` is a
 * default for the layer that generates from it, not for a field.
 */
fun KSType.typeLevelUseCodec(): KSAnnotation? =
    (declaration as? KSClassDeclaration)
        ?.takeIf { it.classKind != ClassKind.INTERFACE }
        ?.useCodecAnnotations()
        ?.singleOrNull()

/** The `object` a `@UseCodec` names, or null when it names something else. */
fun KSAnnotation.codecClass(): KSClassDeclaration? =
    (
        arguments
            .firstOrNull { it.name?.asString() == "codec" }
            ?.value as? KSType
    )?.takeUnless { it.isError }?.declaration as? KSClassDeclaration

/**
 * The `T` of every `Codec<T>` (or its bounding / variable-length / view forms) the codec implements, also
 * through a generic base class (`object C : Base<A>()` where `Base<T> : Codec<T>`): type arguments are
 * followed down the supertypes, which `getAllSuperTypes` does not do.
 */
fun KSClassDeclaration.codecTargets(): List<KSType> = codecTargets(emptyMap())

private fun KSClassDeclaration.codecTargets(bindings: Map<String, KSType>): List<KSType> =
    superTypes
        .map { it.resolve() }
        .filter { !it.isError }
        .flatMap { st ->
            val decl = st.declaration as? KSClassDeclaration ?: return@flatMap emptyList()
            val args =
                st.arguments.map { arg ->
                    val resolved = arg.type?.resolve()
                    val parameter = resolved?.declaration as? KSTypeParameter
                    if (parameter != null) bindings[parameter.name.asString()] else resolved
                }
            if (decl.qualifiedName?.asString() in CODEC_FAMILY) {
                listOfNotNull(args.firstOrNull()?.takeUnless { it.isError })
            } else {
                val inner =
                    decl.typeParameters
                        .map { it.name.asString() }
                        .zip(args)
                        .mapNotNull { (n, t) -> t?.let { n to it } }
                        .toMap()
                decl.codecTargets(inner)
            }
        }.toList()

private fun KSClassDeclaration.display() = qualifiedName?.asString() ?: simpleName.asString()

/**
 * Checks every `@UseCodec` that is not on a message field: on a class (one codec, an `object`
 * implementing `Codec<ThatClass>`, not also `@ProtocolMessage`), on an interface (each codec an
 * `object`, one codec per type), and a repeat on a parameter. Errors land on the annotated line.
 */
internal class UseCodecDeclarationValidator(
    private val logger: KSPLogger,
) {
    fun validate(resolver: Resolver) {
        for (symbol in resolver.getSymbolsWithAnnotation(USE_CODEC_FQN)) {
            when (symbol) {
                is KSValueParameter -> {
                    if (symbol.useCodecAnnotations().size > 1) {
                        logger.error(
                            "more than one @UseCodec on `${symbol.name?.asString()}`. A parameter names one codec; " +
                                "only an interface may repeat @UseCodec (one per type).",
                            symbol,
                        )
                    }
                }
                is KSClassDeclaration ->
                    if (symbol.classKind == ClassKind.INTERFACE) validateInterface(symbol) else validateClass(symbol)
            }
        }
    }

    private fun validateClass(decl: KSClassDeclaration) {
        val name = decl.display()
        val annotations = decl.useCodecAnnotations()
        if (annotations.size > 1) {
            logger.error(
                "$name has more than one @UseCodec. A class names one codec; only an interface may repeat it (one per type).",
                decl,
            )
            return
        }
        val isProtocolMessage =
            decl.annotations.any { ann ->
                ann.shortName.asString() == "ProtocolMessage" &&
                    ann.annotationType
                        .resolve()
                        .declaration.qualifiedName
                        ?.asString() == PROTOCOL_MESSAGE_FQN
            }
        if (isProtocolMessage) {
            logger.error(
                "$name is both @ProtocolMessage and @UseCodec. Pick one: @ProtocolMessage for a generated binary codec, " +
                    "or @UseCodec(YourCodec::class) for your own.",
                decl,
            )
            return
        }
        val ann = annotations.single()
        val codec = ann.codecClass() ?: return
        val codecName = codec.display()
        if (codec.classKind != ClassKind.OBJECT) {
            logger.error(notAnObject(codecName, name), decl)
            return
        }
        val simple = decl.simpleName.asString()
        if (codec.codecTargets().none { it.declaration.qualifiedName == decl.qualifiedName }) {
            logger.error(
                "@UseCodec($codecName::class) on $name references object `$codecName`, which does not implement " +
                    "`com.ditchoom.buffer.codec.Codec<$simple>`. The codec of a type must be a `Codec<$simple>`.",
                decl,
            )
        }
    }

    private fun validateInterface(decl: KSClassDeclaration) {
        val name = decl.display()
        val seen = mutableMapOf<String, String>()
        for (ann in decl.useCodecAnnotations()) {
            val codec = ann.codecClass() ?: continue
            val codecName = codec.display()
            if (codec.classKind != ClassKind.OBJECT) {
                logger.error(notAnObject(codecName, name), decl)
                continue
            }
            val targets = codec.codecTargets()
            if (targets.isEmpty()) {
                logger.error(
                    "@UseCodec($codecName::class) on $name references `$codecName`, which is not a " +
                        "`com.ditchoom.buffer.codec.Codec<T>`.",
                    decl,
                )
                continue
            }
            for (target in targets) {
                val targetName = target.declaration.simpleName.asString()
                val key = target.declaration.qualifiedName?.asString() ?: targetName
                val first = seen.putIfAbsent(key, codecName)
                if (first != null && first != codecName) {
                    logger.error("$name names two codecs for $targetName: $first and $codecName. Keep one.", decl)
                }
            }
        }
    }

    private fun notAnObject(
        codecName: String,
        target: String,
    ) = "@UseCodec($codecName::class) on $target references `$codecName`, which is not a Kotlin `object` declaration. " +
        "The generated code calls `$codecName.decode(...)` directly; write `object ${codecName.substringAfterLast('.')} : Codec<...>`."
}

/**
 * Where a resolved `@UseCodec` was written. The closest wins: [Parameter], then [Interface], then [Type]. Public so the
 * API layers' processors (the generated clients) find a codec the same way buffer-codec does.
 */
enum class UseCodecSource { Parameter, Interface, Type }

class ResolvedUseCodec(
    val annotation: KSAnnotation,
    val source: UseCodecSource,
)

/**
 * The codec for a value of [type] used at [param] inside [iface] (either may be null): the parameter's own
 * `@UseCodec`, else the interface's one whose codec handles [type] (the `T` of its `Codec<T>`), else the
 * one written on the type. This is the rule the API layer applies; buffer-codec itself resolves a message
 * field by parameter, then type, since a field has no interface around it.
 */
fun resolveUseCodec(
    type: KSType,
    param: KSAnnotated?,
    iface: KSClassDeclaration?,
): ResolvedUseCodec? {
    param?.useCodecAnnotations()?.singleOrNull()?.let { return ResolvedUseCodec(it, UseCodecSource.Parameter) }
    val wanted = type.declaration.qualifiedName?.asString()
    iface
        ?.useCodecAnnotations()
        ?.firstOrNull { ann -> ann.codecClass()?.codecTargets()?.any { it.declaration.qualifiedName?.asString() == wanted } == true }
        ?.let { return ResolvedUseCodec(it, UseCodecSource.Interface) }
    return type.typeLevelUseCodec()?.let { ResolvedUseCodec(it, UseCodecSource.Type) }
}
