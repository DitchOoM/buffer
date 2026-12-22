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

/** The public answer other processors call: a named object, nothing, or a name that is not an object (never silently skipped). */
@OptIn(ProcessorSupportApi::class)
class UseCodecLookupTest {
    private val source =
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
        class C(val v: Int)

        abstract class Base<T> : Codec<T> {
            override val wireSize: WireSize = WireSize.exact(4.bytes)
            override fun wireSize(value: T, context: EncodeContext): WireSize = wireSize
            override fun decode(buffer: ReadBuffer, context: DecodeContext): T = error("not run")
            override fun encode(buffer: WriteBuffer, value: T, context: EncodeContext) = error("not run")
        }
        object ACodec : Base<A>()
        object BCodec : Base<B>()
        class NotAnObjectCodec : Base<C>()

        @Probe
        @UseCodec(ACodec::class)
        interface Api {
            fun named(a: A)
            fun parameter(@UseCodec(BCodec::class) b: B)
            fun nothing(b: B)
            fun notAnObject(@UseCodec(NotAnObjectCodec::class) c: C)
        }
        """.trimIndent()

    @Test
    fun theAnswerIsANamedObjectNothingOrANameThatIsNoObject() {
        val reported = mutableListOf<String>()
        val probe =
            object : SymbolProcessorProvider {
                override fun create(environment: SymbolProcessorEnvironment): SymbolProcessor =
                    object : SymbolProcessor {
                        override fun process(resolver: Resolver): List<KSAnnotated> {
                            for (symbol in resolver.getSymbolsWithAnnotation("test.Probe")) {
                                val api = symbol as? KSClassDeclaration ?: continue
                                for (fn in api.getDeclaredFunctions()) {
                                    val p = fn.parameters.single()
                                    reported +=
                                        fn.simpleName.asString() + "=" +
                                        when (val found = lookupUseCodec(p.type.resolve(), p, api)) {
                                            UseCodecLookup.None -> "None"
                                            is UseCodecLookup.Named -> "Named ${found.codec.simpleName.asString()}@${found.site}"
                                            is UseCodecLookup.NotAnObject -> "NotAnObject@${found.site}"
                                        }
                                }
                            }
                            return emptyList()
                        }
                    }
            }
        val result =
            KotlinCompilation()
                .apply {
                    sources = listOf(SourceFile.kotlin("Test.kt", source))
                    inheritClassPath = true
                    messageOutputStream = System.out
                    useKsp2()
                    configureKsp { symbolProcessorProviders += probe }
                }.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        assertEquals(
            listOf("named=Named ACodec@Interface", "notAnObject=NotAnObject@Parameter", "nothing=None", "parameter=Named BCodec@Parameter"),
            reported.sorted(),
        )
    }
}
