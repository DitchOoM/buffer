package com.ditchoom.buffer.codec.processor

import com.google.devtools.ksp.processing.Resolver
import com.google.devtools.ksp.processing.SymbolProcessor
import com.google.devtools.ksp.processing.SymbolProcessorEnvironment
import com.google.devtools.ksp.processing.SymbolProcessorProvider
import com.google.devtools.ksp.symbol.KSAnnotated
import com.google.devtools.ksp.symbol.KSClassDeclaration
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.kspSourcesDir
import com.tschuchort.compiletesting.useKsp2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The name another processor refers to must be the name the processor really writes. This runs the real processor on a nested, a
 * sealed and a `@Packed` type, asks [generatedCodecName] for each, and looks the answer up in the generated sources.
 */
@OptIn(ProcessorSupportApi::class)
class GeneratedCodecNameTest {
    private val answers = mutableMapOf<String, String?>()
    private val flags = mutableMapOf<String, Pair<Boolean, Boolean>>()

    private val source =
        """
        package test.deep

        import com.ditchoom.buffer.codec.annotations.Packed
        import com.ditchoom.buffer.codec.annotations.PacketType
        import com.ditchoom.buffer.codec.annotations.ProtocolMessage
        import kotlin.jvm.JvmInline

        class Plain(val v: Int)

        @ProtocolMessage
        data class Top(val a: UByte)

        class Outer {
            @ProtocolMessage
            data class Inner(val a: UByte)
        }

        @ProtocolMessage
        sealed interface Command {
            @PacketType(0x01)
            @ProtocolMessage
            data class Set(val r: UByte) : Command

            @PacketType(0x02)
            @ProtocolMessage
            data object Reset : Command
        }

        @Packed
        @JvmInline
        value class Reading internal constructor(val bits: Long) {
            val celsius: Float get() = unpackCelsius()
            val seconds: Short get() = unpackSeconds()
            val sensor: Short get() = unpackSensor()
        }
        """.trimIndent()

    private val asker =
        SymbolProcessorProvider { _: SymbolProcessorEnvironment ->
            object : SymbolProcessor {
                override fun process(resolver: Resolver): List<KSAnnotated> {
                    resolver.getAllFiles().flatMap { it.declarations }.forEach { visit(it) }
                    return emptyList()
                }

                private fun visit(d: com.google.devtools.ksp.symbol.KSDeclaration) {
                    if (d !is KSClassDeclaration || d.packageName.asString() != "test.deep") return
                    val key = d.qualifiedName!!.asString()
                    answers[key] = d.generatedCodecName()?.canonicalName
                    flags[key] = d.isProtocolMessage() to d.isPacked()
                    d.declarations.forEach { visit(it) }
                }
            }
        }

    @Test
    fun theNameIsTheObjectTheProcessorWrites() {
        val compilation =
            KotlinCompilation().apply {
                sources = listOf(SourceFile.kotlin("Test.kt", source))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp {
                    symbolProcessorProviders += ProtocolMessageProcessorProvider()
                    symbolProcessorProviders += asker
                }
            }
        val result = compilation.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val generated =
            compilation.kspSourcesDir
                .walkTopDown()
                .filter { it.extension == "kt" }
                .joinToString("\n") { it.readText() }

        val expected =
            mapOf(
                "test.deep.Top" to "test.deep.TopCodec",
                "test.deep.Outer.Inner" to "test.deep.OuterInnerCodec",
                "test.deep.Command" to "test.deep.CommandCodec",
                "test.deep.Command.Set" to "test.deep.CommandSetCodec",
                "test.deep.Command.Reset" to "test.deep.CommandResetCodec",
                "test.deep.Reading" to "test.deep.ReadingCodec",
            )
        for ((type, name) in expected) {
            assertEquals(name, answers[type], "the answer for $type")
            val simple = name.substringAfterLast('.')
            assertTrue(Regex("""object\s+$simple\b""").containsMatchIn(generated), "the processor wrote no `object $simple` for $type")
        }
        assertEquals(null, answers["test.deep.Plain"])
        assertEquals(null, answers["test.deep.Outer"])
        assertEquals(true to false, flags["test.deep.Command"])
        assertEquals(true to false, flags["test.deep.Outer.Inner"])
        assertEquals(false to true, flags["test.deep.Reading"])
        assertEquals(false to false, flags["test.deep.Plain"])
    }
}
