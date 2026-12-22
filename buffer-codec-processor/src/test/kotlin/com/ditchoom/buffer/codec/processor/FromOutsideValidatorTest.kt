package com.ditchoom.buffer.codec.processor

import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.useKsp2
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `@FromOutside`: the errors, each at its line, and the compile failure for a value nobody passed. */
class FromOutsideValidatorTest {
    private val imports =
        """
        package test

        import com.ditchoom.buffer.codec.annotations.FromOutside
        import com.ditchoom.buffer.codec.annotations.LengthPrefixed
        import com.ditchoom.buffer.codec.annotations.PacketType
        import com.ditchoom.buffer.codec.annotations.ProtocolMessage
        import com.ditchoom.buffer.codec.annotations.RemainingBytes
        import kotlin.jvm.JvmInline

        @JvmInline
        value class Sensor(val raw: Int)

        """.trimIndent()

    // The body starts on line 12 of the file; `first` is the line of its first line plus the blank one before it.
    private val first = 13

    @Test
    fun generatesAnEncoderWhoseDecodeAsksForTheValue() {
        val ok =
            compile(
                """
                @ProtocolMessage
                data class Sample(@FromOutside val sensor: Sensor, val celsius: Float)

                fun use(buffer: com.ditchoom.buffer.ReadBuffer): Sample =
                    SampleCodec.decode(buffer, com.ditchoom.buffer.codec.DecodeContext.Empty, Sensor(1))
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.OK, ok.exitCode, ok.messages)
    }

    @Test
    fun aMissingValueDoesNotCompile() {
        val result =
            compile(
                """
                @ProtocolMessage
                data class Sample(@FromOutside val sensor: Sensor, val celsius: Float)

                fun use(buffer: com.ditchoom.buffer.ReadBuffer): Sample =
                    SampleCodec.decode(buffer, com.ditchoom.buffer.codec.DecodeContext.Empty)
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains("No value passed for parameter 'sensor'"), result.messages)
    }

    @Test
    fun noDefaultNoNullNoWireAnnotationNoReservedName() {
        assertError(
            compile("@ProtocolMessage\ndata class M(@FromOutside val sensor: Sensor = Sensor(0), val x: Int)"),
            "@FromOutside test.M.sensor has a default value. There is no default for a value the caller owns: remove `= ...`, and decode will require `sensor`.",
            first + 1,
        )
        assertError(
            compile("@ProtocolMessage\ndata class M(@FromOutside val sensor: Sensor?, val x: Int)"),
            "@FromOutside test.M.sensor is nullable. A missing value is not null: the caller must hand it in, so write `val sensor: Sensor`.",
            first + 1,
        )
        assertError(
            compile("@ProtocolMessage\ndata class M(@FromOutside @LengthPrefixed val s: String, val x: Int)"),
            "@FromOutside test.M.s cannot also carry @LengthPrefixed: the codec neither writes nor reads it, so no wire annotation applies.",
            first + 1,
        )
        assertError(
            compile("@ProtocolMessage\ndata class M(@FromOutside val buffer: Int, val x: Int)"),
            "@FromOutside test.M.buffer is named `buffer`, which is already a parameter of the generated decode. Rename it.",
            first + 1,
        )
    }

    @Test
    fun placesThatCannotPassTheValueOnAreErrors() {
        assertError(
            compile(
                """
                @ProtocolMessage
                data class Inner(@FromOutside val sensor: Sensor, val x: Int)

                @ProtocolMessage
                data class Outer(val items: List<Inner>)
                """,
            ),
            "test.Outer.items holds Inner, which asks for outside values (sensor), " +
                "so it can only be a plain, non-null field of a message: not a list element, not length-prefixed, not conditional, not a sealed parent.",
            first + 4,
        )
        assertError(
            compile(
                """
                @ProtocolMessage
                sealed interface Pkt

                @ProtocolMessage
                @PacketType(1)
                data class Variant(@FromOutside val sensor: Sensor, val x: Int) : Pkt
                """,
            ),
            "test.Variant has @FromOutside parameters, but a sealed variant cannot take outside values yet",
            first + 5,
        )
        assertError(
            compile("@ProtocolMessage\n@JvmInline\nvalue class V(@FromOutside val sensor: Int)"),
            "has @FromOutside parameters, but a value class is one value and has no room for another.",
            first + 2,
        )
    }

    @Test
    fun aUserCodecCannotTakeOutsideValues() {
        assertError(
            compile(
                """
                @ProtocolMessage
                @com.ditchoom.buffer.codec.annotations.UseCodec(Nope::class)
                data class M(@FromOutside val sensor: Sensor, val x: Int)

                object Nope
                """,
            ),
            "test.M has @FromOutside parameters (sensor) and its own @UseCodec(Nope): " +
                "that decoder reads the whole message from the bytes and cannot be given sensor. " +
                "Keep the outside values on an envelope and let the body keep its codec: " +
                "make `MBody(x: Int)` the class Nope handles, and write " +
                "`@ProtocolMessage data class M(@FromOutside val sensor: Sensor, @UseCodec(Nope::class) val body: MBody)`.",
            first + 2,
        )
    }

    @Test
    fun theSameNameWithAnotherTypeIsAnError() {
        assertError(
            compile(
                """
                @ProtocolMessage
                data class Inner(@FromOutside val sensor: Sensor, val x: Int)

                @ProtocolMessage
                data class Outer(@FromOutside val sensor: Int, val inner: Inner)
                """,
            ),
            "needs outside value `sensor: test.Sensor` but Outer already has `sensor: kotlin.Int`. " +
                "One name is one value: give them the same type or rename one.",
            first + 4,
        )
    }

    private fun assertError(
        result: JvmCompilationResult,
        text: String,
        line: Int,
    ) {
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains(text), "expected:\n$text\nin:\n${result.messages}")
        assertTrue(result.messages.contains("Test.kt:$line:"), "expected line $line:\n${result.messages}")
    }

    private fun compile(
        @Language("kotlin") body: String,
    ): JvmCompilationResult =
        KotlinCompilation()
            .apply {
                sources = listOf(SourceFile.kotlin("Test.kt", imports + "\n" + body.trimIndent()))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp { symbolProcessorProviders += ProtocolMessageProcessorProvider() }
            }.compile()
}
