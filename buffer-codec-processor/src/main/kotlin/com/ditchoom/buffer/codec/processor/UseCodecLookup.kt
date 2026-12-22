package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.symbol.ClassKind
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSAnnotation
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.google.devtools.ksp.symbol.KSType
import com.squareup.kotlinpoet.ClassName

/**
 * Marks what this module offers to OTHER KSP processors (a generated client that must find a message's codec the way buffer-codec
 * does). It is not for applications, and a change here is not a change to the codecs buffer-codec generates, so it can move between
 * alphas: an `@OptIn(ProcessorSupportApi::class)` at the use says the caller knows that.
 */
@RequiresOptIn(
    level = RequiresOptIn.Level.ERROR,
    message = "Support API for other KSP processors; it may change between releases. Opt in with @OptIn(ProcessorSupportApi::class).",
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.CLASS, AnnotationTarget.FUNCTION)
annotation class ProcessorSupportApi

/** Where a `@UseCodec` was written. The closest wins: [Parameter], then [Interface], then [Type]. */
@ProcessorSupportApi
enum class UseCodecSite { Parameter, Interface, Type }

/** What [lookupUseCodec] found. */
@ProcessorSupportApi
sealed interface UseCodecLookup {
    /** Nothing names a codec for this use: the caller falls back to the codec buffer-codec generates, or to its own. */
    data object None : UseCodecLookup

    /** The Kotlin `object` [codec] is the codec, named at [site]. The generated code calls `Codec.decode(...)` on it directly. */
    class Named(
        val codec: KSClassDeclaration,
        val site: UseCodecSite,
    ) : UseCodecLookup

    /**
     * A `@UseCodec` at [site] names something that is not a Kotlin `object` (a class, an interface, or a type that does not resolve):
     * the caller reports it at [annotation]. It is never skipped, because falling through to another codec would hide the mistake.
     */
    class NotAnObject(
        val annotation: KSAnnotation,
        val site: UseCodecSite,
    ) : UseCodecLookup
}

/**
 * The codec named for a value of [type] used at [parameter] inside [api] (either may be null): the parameter's own `@UseCodec`, else the
 * one on [api] whose codec handles [type] (the `T` of its `Codec<T>`), else the one written on the type. This is the rule the generated
 * clients apply; a message field has no interface around it, so buffer-codec itself looks at the parameter, then the type.
 */
@ProcessorSupportApi
fun lookupUseCodec(
    type: KSType,
    parameter: KSAnnotated?,
    api: KSClassDeclaration?,
): UseCodecLookup {
    val found = resolveUseCodec(type, parameter, api) ?: return UseCodecLookup.None
    val site =
        when (found.source) {
            UseCodecSource.Parameter -> UseCodecSite.Parameter
            UseCodecSource.Interface -> UseCodecSite.Interface
            UseCodecSource.Type -> UseCodecSite.Type
        }
    val codec = found.annotation.codecClass()
    return if (codec != null && codec.classKind == ClassKind.OBJECT) {
        UseCodecLookup.Named(codec, site)
    } else {
        UseCodecLookup.NotAnObject(found.annotation, site)
    }
}

private const val PROTOCOL_MESSAGE = "com.ditchoom.buffer.codec.annotations.ProtocolMessage"

/** Whether this class is annotated `@ProtocolMessage`: the processor generates a codec for it, or for its variants if it is sealed. */
@ProcessorSupportApi
fun KSClassDeclaration.isProtocolMessage(): Boolean =
    annotations.any { ann ->
        ann.shortName.asString() == "ProtocolMessage" &&
            ann.annotationType
                .resolve()
                .declaration.qualifiedName
                ?.asString() == PROTOCOL_MESSAGE
    }

/** Whether this class is annotated `@Packed`: a value class over a bit-packed storage with a generated factory and codec. */
@ProcessorSupportApi
fun KSClassDeclaration.isPacked(): Boolean = (this as KSAnnotated).isPacked()

/**
 * The `object` the processor generates for this class, by name: its package and simple name, or null when the class is neither
 * `@ProtocolMessage` nor `@Packed`. A nested class is flattened (`Outer.Inner` is `OuterInnerCodec`); a sealed class has the codec of the
 * whole hierarchy under its own name, and each variant its own. The name is a rule of the processor and need not exist yet in the round the
 * caller asks, so a generated client can refer to it before the processor has written it.
 */
@ProcessorSupportApi
fun KSClassDeclaration.generatedCodecName(): ClassName? =
    when {
        isPacked() -> ClassName(packageName.asString(), packedCodecName())
        isProtocolMessage() -> ClassName(packageName.asString(), flattenedCodecName())
        else -> null
    }
