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

/** `@Packed`: what it generates, and the error at the exact line for every shape it refuses. */
class PackedValidatorTest {
    private val imports =
        """
        package test

        import com.ditchoom.buffer.codec.annotations.Packed
        import com.ditchoom.buffer.codec.annotations.ProtocolMessage
        import com.ditchoom.buffer.codec.annotations.WireOrder
        import com.ditchoom.buffer.codec.annotations.Endianness
        import kotlin.jvm.JvmInline

        """.trimIndent()

    private var kspDir: java.io.File = java.io.File(".")

    @Test
    fun generatesWhileTheGettersStillCallFunctionsThatDoNotExistYet() {
        // Before the first build `unpackCelsius()` is unresolved. KSP only reads declarations.
        val result =
            compile(
                """
                @Packed
                @JvmInline
                value class Reading internal constructor(val bits: Long) {
                    val celsius: Float get() = unpackCelsius()
                    val seconds: Short get() = unpackSeconds()
                    val sensor: Short get() = unpackSensor()
                }
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val text = kspDir.walkTopDown().first { it.name == "ReadingPacked.kt" }.readText()
        assertTrue(text.contains("internal fun Reading.unpackCelsius(): Float ="), text)
        assertTrue(text.contains("fun Reading(\n    celsius: Float,\n    seconds: Short,\n    sensor: Short,\n): Reading ="), text)
        assertTrue(text.contains("object ReadingCodec : Codec<Reading>"), text)
    }

    @Test
    fun aPartWithoutADeclaredTypeIsAnError() {
        val result =
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Int) {
                    val a get() = unpackA()
                    val b: Short get() = unpackB()
                }
                """,
            )
        assertError(
            result,
            "part `a` of test.R has no declared type. Write it: `val a: Short get() = unpackA()`; the type is what the build reads.",
            line = 12,
        )
    }

    @Test
    fun aComputedPropertyIsNotAPart() {
        val result =
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Int) {
                    val a: Short get() = unpackA()
                    val b: Short get() = unpackB()
                    val sum: Int get() = a + b
                }
                """,
            )
        assertError(
            result,
            "`sum` has no backing field, so @Packed takes it as a part, but its getter is not `get() = unpackSum()`. " +
                "A computed property cannot sit in a @Packed class: write it as an extension function, `val R.sum: ... get() = ...`.",
            line = 14,
        )
    }

    @Test
    fun partsThatNeedMoreThanTheStorageNameBothNumbers() {
        val result =
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Int) {
                    val a: Int get() = unpackA()
                    val b: Short get() = unpackB()
                }
                """,
            )
        assertError(result, "test.R's parts need 6 bytes but `bits: Int` holds 4. Use a bigger storage type or drop a part.", line = 11)
    }

    @Test
    fun anEightByteOrSingleOrEnumPartSaysWhatToWrite() {
        assertError(
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Long) {
                    val a: Long get() = unpackA()
                    val b: Short get() = unpackB()
                }
                """,
            ),
            "part `a` of test.R is Long, 8 bytes, which fills a Long alone. Packing needs several parts: wrap it plainly with " +
                "`@ProtocolMessage @JvmInline value class X(val a: Long)` instead.",
            line = 12,
        )
        assertError(
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Long) {
                    val a: Short get() = unpackA()
                }
                """,
            ),
            "test.R has 1 part. @Packed packs several; one value needs no packing, write a plain `@ProtocolMessage @JvmInline value class R(val x: Short)`.",
            line = 11,
        )
        assertError(
            compile(
                """
                enum class Mode { A, B }
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Long) {
                    val m: Mode get() = unpackM()
                    val b: Short get() = unpackB()
                }
                """,
            ),
            "part `m` of test.R is the enum Mode, which has no fixed width (an enum rides the wire as a varint). Use a Byte or Short part and convert it in an extension function.",
            line = 13,
        )
    }

    @Test
    fun theConstructorAndStorageAreChecked() {
        assertError(
            compile(
                """
                @Packed
                @JvmInline
                value class R(val bits: Long) {
                    val a: Short get() = unpackA()
                    val b: Short get() = unpackB()
                }
                """,
            ),
            "test.R's constructor must be `internal`, so the generated factory R(...) is the way in and no caller can pass spare bits. " +
                "Write: value class R internal constructor(val bits: Long)",
            line = 11,
        )
        assertError(
            compile(
                """
                @Packed
                @JvmInline
                value class R internal constructor(val bits: Short) {
                    val a: Byte get() = unpackA()
                    val b: Byte get() = unpackB()
                }
                """,
            ),
            "@Packed storage must be one `val` of type Int, UInt, Long or ULong, but test.R has `bits: kotlin.Short`. " +
                "Write: value class R internal constructor(val bits: Long)",
            line = 11,
        )
        assertError(
            compile(
                """
                @Packed
                data class R(val a: Short, val b: Short)
                """,
            ),
            "@Packed goes on a top-level `@JvmInline value class`, but test.R is not one.",
            line = 10,
        )
        assertError(
            compile(
                """
                @Packed
                @ProtocolMessage
                @JvmInline
                value class R internal constructor(val bits: Long) {
                    val a: Short get() = unpackA()
                    val b: Short get() = unpackB()
                }
                """,
            ),
            "test.R is both @Packed and @ProtocolMessage.",
            line = 12,
        )
    }

    private fun assertError(
        result: JvmCompilationResult,
        text: String,
        line: Int,
    ) {
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains(text), "expected:\n$text\nin:\n${result.messages}")
        assertTrue(result.messages.contains("Test.kt:$line:"), "expected the error on line $line:\n${result.messages}")
    }

    private fun compile(
        @Language("kotlin") body: String,
    ): JvmCompilationResult =
        KotlinCompilation()
            .also { kspDir = it.kspSourcesDir }
            .apply {
                sources = listOf(SourceFile.kotlin("Test.kt", imports + "\n" + body.trimIndent()))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp {
                    symbolProcessorProviders += ProtocolMessageProcessorProvider()
                }
            }.compile()
}
