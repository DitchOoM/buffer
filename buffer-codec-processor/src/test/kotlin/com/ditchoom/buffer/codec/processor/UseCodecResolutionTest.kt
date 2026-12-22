package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.getDeclaredFunctions
import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.useKsp2
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The closest `@UseCodec` wins: parameter, then interface, then type. A probe processor walks the methods of
 * an interface marked `@Probe`, resolves the codec for each parameter, and reports `method.param=Codec@source`.
 */
class UseCodecResolutionTest {
    private val prelude =
        """
        package test

        import com.ditchoom.buffer.ReadBuffer
        import com.ditchoom.buffer.WriteBuffer
        import com.ditchoom.buffer.bytes
        import com.ditchoom.buffer.codec.Codec
        import com.ditchoom.buffer.codec.DecodeContext
        import com.ditchoom.buffer.codec.EncodeContext
        import com.ditchoom.buffer.codec.WireSize
        import com.ditchoom.buffer.codec.annotations.UseCodec

        annotation class Probe

        class A(val v: Int)
        class B(val v: Int)

        abstract class Base<T> : Codec<T> {
            override val wireSize: WireSize = WireSize.exact(4.bytes)
            override fun wireSize(value: T, context: EncodeContext): WireSize = wireSize
        }
        object ParamACodec : Base<A>() {
            override fun decode(buffer: ReadBuffer, context: DecodeContext) = A(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: A, context: EncodeContext) { buffer.writeInt(value.v) }
        }
        object IfaceACodec : Base<A>() {
            override fun decode(buffer: ReadBuffer, context: DecodeContext) = A(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: A, context: EncodeContext) { buffer.writeInt(value.v) }
        }
        object IfaceBCodec : Base<B>() {
            override fun decode(buffer: ReadBuffer, context: DecodeContext) = B(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: B, context: EncodeContext) { buffer.writeInt(value.v) }
        }
        object TypeACodec : Base<A>() {
            override fun decode(buffer: ReadBuffer, context: DecodeContext) = A(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: A, context: EncodeContext) { buffer.writeInt(value.v) }
        }
        object TypeBCodec : Base<B>() {
            override fun decode(buffer: ReadBuffer, context: DecodeContext) = B(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: B, context: EncodeContext) { buffer.writeInt(value.v) }
        }
        """.trimIndent()

    private fun resolve(body: String): List<String> = resolveIn(prelude, body)

    private val withTypeCodecs =
        prelude
            .replace("class A(val v: Int)", "@UseCodec(TypeACodec::class)\nclass A(val v: Int)")
            .replace("class B(val v: Int)", "@UseCodec(TypeBCodec::class)\nclass B(val v: Int)")

    private fun resolveWithTypeCodecs(body: String): List<String> = resolveIn(withTypeCodecs, body)

    @Test
    fun parameterBeatsInterfaceAndType() {
        val r =
            resolve(
                """
                @Probe
                @UseCodec(IfaceACodec::class)
                interface Api {
                    fun m(@UseCodec(ParamACodec::class) a: A, other: A)
                }
                """,
            )
        assertEquals(listOf("m.a=ParamACodec@Parameter", "m.other=IfaceACodec@Interface"), r)
    }

    @Test
    fun parameterBeatsType() {
        val r =
            resolveWithTypeCodecs(
                """
                @Probe
                interface Api {
                    fun m(@UseCodec(ParamACodec::class) a: A)
                }
                """,
            )
        assertEquals(listOf("m.a=ParamACodec@Parameter"), r)
    }

    @Test
    fun interfaceBeatsType() {
        val r =
            resolveWithTypeCodecs(
                """
                @Probe
                @UseCodec(IfaceACodec::class)
                interface Api {
                    fun m(a: A, b: B)
                }
                """,
            )
        // A has a type codec and an interface codec: the interface is closer. B has only the type codec.
        assertEquals(listOf("m.a=IfaceACodec@Interface", "m.b=TypeBCodec@Type"), r)
    }

    @Test
    fun anInterfaceNamesOneCodecPerTypeAndEachIsFound() {
        val r =
            resolveWithTypeCodecs(
                """
                @Probe
                @UseCodec(IfaceACodec::class)
                @UseCodec(IfaceBCodec::class)
                interface Api {
                    fun m(a: A, b: B)
                }
                """,
            )
        assertEquals(listOf("m.a=IfaceACodec@Interface", "m.b=IfaceBCodec@Interface"), r)
    }

    @Test
    fun nothingNamedMeansNone() {
        assertEquals(listOf("m.a=none"), resolve("@Probe\ninterface Api { fun m(a: A) }"))
    }

    private fun resolveIn(
        source: String,
        body: String,
    ): List<String> {
        val reported = mutableListOf<String>()
        val probe = probeProvider(reported)
        val result =
            KotlinCompilation()
                .apply {
                    sources = listOf(SourceFile.kotlin("Test.kt", source + "\n" + body.trimIndent()))
                    inheritClassPath = true
                    messageOutputStream = System.out
                    useKsp2()
                    configureKsp { symbolProcessorProviders += probe }
                }.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        return reported.sorted()
    }

    private fun probeProvider(reported: MutableList<String>): SymbolProcessorProvider =
        object : SymbolProcessorProvider {
            override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
                object : SymbolProcessor {
                    override fun process(resolver: Resolver): List<KSAnnotated> {
                        for (symbol in resolver.getSymbolsWithAnnotation("test.Probe")) {
                            val iface = symbol as? KSClassDeclaration ?: continue
                            for (fn in iface.getDeclaredFunctions()) {
                                for (p in fn.parameters) {
                                    val r = resolveUseCodec(p.type.resolve(), p, iface)
                                    val codec =
                                        r
                                            ?.annotation
                                            ?.codecClass()
                                            ?.simpleName
                                            ?.asString()
                                    reported +=
                                        "${fn.simpleName.asString()}.${p.name?.asString()}=${if (r == null) "none" else "$codec@${r.source}"}"
                                }
                            }
                        }
                        return emptyList()
                    }
                }
        }
}
