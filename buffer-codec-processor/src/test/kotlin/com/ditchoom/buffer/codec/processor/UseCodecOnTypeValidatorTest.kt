package com.ditchoom.buffer.codec.processor

import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.kspSourcesDir
import com.tschuchort.compiletesting.useKsp2
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `@UseCodec` on a type or an interface (K5), and the error for a plain `@ProtocolMessage class`.
 * The closest codec wins: a field's own `@UseCodec`, then the one on the field's type.
 */
class UseCodecOnTypeValidatorTest {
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
        import com.ditchoom.buffer.codec.annotations.ProtocolMessage
        import com.ditchoom.buffer.codec.annotations.UseCodec

        class Alert(val code: Int)

        object AlertCodec : Codec<Alert> {
            override val wireSize: WireSize = WireSize.exact(4.bytes)
            override fun decode(buffer: ReadBuffer, context: DecodeContext): Alert = Alert(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: Alert, context: EncodeContext) {
                buffer.writeInt(value.code)
            }
            override fun wireSize(value: Alert, context: EncodeContext): WireSize = WireSize.exact(4.bytes)
        }

        object OtherAlertCodec : Codec<Alert> {
            override val wireSize: WireSize = WireSize.exact(4.bytes)
            override fun decode(buffer: ReadBuffer, context: DecodeContext): Alert = Alert(buffer.readInt())
            override fun encode(buffer: WriteBuffer, value: Alert, context: EncodeContext) {
                buffer.writeInt(value.code)
            }
            override fun wireSize(value: Alert, context: EncodeContext): WireSize = WireSize.exact(4.bytes)
        }

        object IntCodec : Codec<Int> {
            override val wireSize: WireSize = WireSize.exact(4.bytes)
            override fun decode(buffer: ReadBuffer, context: DecodeContext): Int = buffer.readInt()
            override fun encode(buffer: WriteBuffer, value: Int, context: EncodeContext) {
                buffer.writeInt(value)
            }
            override fun wireSize(value: Int, context: EncodeContext): WireSize = WireSize.exact(4.bytes)
        }
        """.trimIndent()

    private var kspDir: java.io.File = java.io.File(".")

    private fun generated(
        result: JvmCompilationResult,
        name: String,
    ): String =
        kspDir
            .walkTopDown()
            .first { it.name == name }
            .readText()

    @Test
    fun aFieldTakesTheCodecNamedOnItsType() {
        val result =
            compile(
                """
                @ProtocolMessage
                data class Frame(val id: Int, val alert: Alert)
                """,
                typeCodec = "AlertCodec",
            )
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        assertTrue(generated(result, "FrameCodec.kt").contains("AlertCodec.decode"), "type-level codec used")
    }

    @Test
    fun theFieldsOwnCodecBeatsTheTypes() {
        val result =
            compile(
                """
                @ProtocolMessage
                data class Frame(@UseCodec(OtherAlertCodec::class) val alert: Alert)
                """,
                typeCodec = "AlertCodec",
            )
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val text = generated(result, "FrameCodec.kt")
        assertTrue(text.contains("OtherAlertCodec.decode"), "field codec used:\n$text")
        assertTrue(!text.contains(" AlertCodec.decode"), "type codec not used:\n$text")
    }

    @Test
    fun aCodecOfTheWrongTypeOnAClassIsAnErrorAtThatLine() {
        val (result, line) =
            compileLine(
                """
                @ProtocolMessage
                data class Frame(val alert: Alert)
                """,
                typeCodec = "IntCodec",
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(
            result.messages.contains(
                "@UseCodec(test.IntCodec::class) on test.Alert references object `test.IntCodec`, " +
                    "which does not implement `com.ditchoom.buffer.codec.Codec<Alert>`",
            ),
            result.messages,
        )
        assertTrue(result.messages.contains("Test.kt:$line"), "error is on the class line $line:\n${result.messages}")
    }

    @Test
    fun aCodecThatIsNotAnObjectOnAClassIsAnError() {
        val result =
            compile(
                """
                class NotAnObject : Codec<Alert> by AlertCodec
                @ProtocolMessage
                data class Frame(val alert: Alert)
                """,
                typeCodec = "NotAnObject",
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains("not a Kotlin `object` declaration"), result.messages)
    }

    @Test
    fun aClassCannotNameTwoCodecsOrBeAProtocolMessageToo() {
        val twice =
            compileRaw(
                """
                @UseCodec(AlertCodec::class)
                @UseCodec(OtherAlertCodec::class)
                class Twice(val code: Int)
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, twice.exitCode, twice.messages)
        assertTrue(twice.messages.contains("more than one @UseCodec"), twice.messages)

        val both =
            compileRaw(
                """
                @ProtocolMessage
                @UseCodec(AlertCodec::class)
                data class Both(val code: Int)
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, both.exitCode, both.messages)
        assertTrue(both.messages.contains("test.Both is both @ProtocolMessage and @UseCodec"), both.messages)
    }

    @Test
    fun anInterfaceMayNameOneCodecPerType() {
        val ok =
            compileRaw(
                """
                @UseCodec(AlertCodec::class)
                @UseCodec(IntCodec::class)
                interface Api
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.OK, ok.exitCode, ok.messages)

        val dup =
            compileRaw(
                """
                @UseCodec(AlertCodec::class)
                @UseCodec(OtherAlertCodec::class)
                interface Api
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, dup.exitCode, dup.messages)
        assertTrue(
            dup.messages.contains("test.Api names two codecs for Alert: test.AlertCodec and test.OtherAlertCodec"),
            dup.messages,
        )
    }

    @Test
    fun aRepeatedUseCodecOnAParameterIsAnError() {
        val result =
            compileRaw(
                """
                @ProtocolMessage
                data class Frame(@UseCodec(IntCodec::class) @UseCodec(IntCodec::class) val x: Int)
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains("more than one @UseCodec"), result.messages)
    }

    @Test
    fun aPlainProtocolMessageClassIsAnErrorThatSaysWhatToWrite() {
        val result =
            compileRaw(
                """
                @ProtocolMessage
                class Plain(val a: Int, val b: Int)
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(
            result.messages.contains(
                "test.Plain is a plain class, so it gets no codec. Make it a `data class` (or a `@JvmInline value class`) " +
                    "with its fields as `val` constructor parameters, or name your own codec with @UseCodec(YourCodec::class) on the class.",
            ),
            result.messages,
        )
    }

    @Test
    fun aSealedClassProtocolMessageIsAnErrorThatSaysWhatToWrite() {
        val result =
            compileRaw(
                """
                @ProtocolMessage
                sealed class Shape
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains("test.Shape is a sealed class. Write a `sealed interface`"), result.messages)
    }

    private fun withTypeCodec(
        body: String,
        typeCodec: String,
    ): Pair<String, Int> {
        val marker = "class Alert(val code: Int)"
        val source = prelude.replace(marker, "@UseCodec($typeCodec::class)\n$marker") + "\n" + body.trimIndent()
        // KSP reports a class at its `class` line, the one after the annotation.
        return source to source.lines().indexOfFirst { it.startsWith("@UseCodec($typeCodec::class)") } + 2
    }

    private fun compile(
        @Language("kotlin") body: String,
        typeCodec: String,
    ): JvmCompilationResult = run(withTypeCodec(body, typeCodec).first)

    private fun compileLine(
        @Language("kotlin") body: String,
        typeCodec: String,
    ): Pair<JvmCompilationResult, Int> = withTypeCodec(body, typeCodec).let { run(it.first) to it.second }

    private fun compileRaw(
        @Language("kotlin") body: String,
    ): JvmCompilationResult = run(prelude + "\n" + body.trimIndent())

    private fun run(source: String): JvmCompilationResult =
        KotlinCompilation()
            .also { kspDir = it.kspSourcesDir }
            .apply {
                sources = listOf(SourceFile.kotlin("Test.kt", source))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp {
                    symbolProcessorProviders += ProtocolMessageProcessorProvider()
                }
            }.compile()
}
