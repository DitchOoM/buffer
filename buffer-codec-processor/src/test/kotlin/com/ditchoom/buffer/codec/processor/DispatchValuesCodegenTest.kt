package com.ditchoom.buffer.codec.processor

import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.kspSourcesDir
import com.tschuchort.compiletesting.useKsp2
import org.intellij.lang.annotations.Language
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The first-byte routing surface of a generated dispatcher (owner decision O9): protocols that share
 * a UDP port ask a dispatcher whether a first byte is theirs without decoding anything.
 *
 * Every dispatcher gets `dispatchValueCount` / `dispatchValueAt` / `isDispatchValue`. Only a
 * discriminator that is exactly one wire byte gets `dispatchValueOf(firstByte)`; a wider one cannot
 * be built from one byte, so the member is absent and a call fails to compile.
 */
class DispatchValuesCodegenTest {
    @Test
    fun `packet type dispatcher lists its values and maps a first byte to itself`() {
        val code =
            generated(
                "TestCodec.kt",
                """
                package test
                import com.ditchoom.buffer.codec.annotations.PacketType
                import com.ditchoom.buffer.codec.annotations.ProtocolMessage

                @ProtocolMessage
                sealed interface Test {
                    @PacketType(0x01) @ProtocolMessage data class A(val x: UByte) : Test
                    @PacketType(0x7F) @ProtocolMessage data class B(val x: UByte) : Test
                }
                """.trimIndent(),
            )
        assertTrue("val dispatchValueCount: Int" in code, code)
        assertTrue("1 -> 0x01" in code && "else -> throw IndexOutOfBoundsException" in code, code)
        assertTrue("0x01, 0x7F -> true" in code.replace("\n", " ").replace(Regex(" +"), " "), code)
        assertTrue("fun dispatchValueOf(firstByte: Int): Int" in code, code)
        assertTrue("return firstByte and 0xFF" in code, code)
    }

    @Test
    fun `one byte discriminator value class builds from the first byte`() {
        val code =
            generated(
                "TestCodec.kt",
                """
                package test
                import com.ditchoom.buffer.codec.annotations.DispatchOn
                import com.ditchoom.buffer.codec.annotations.DispatchValue
                import com.ditchoom.buffer.codec.annotations.PacketType
                import com.ditchoom.buffer.codec.annotations.ProtocolMessage

                @JvmInline
                @ProtocolMessage
                value class Kind(val raw: UByte) {
                    @DispatchValue val id: Int get() = raw.toInt() and 0x0F
                }

                @DispatchOn(Kind::class)
                @ProtocolMessage
                sealed interface Test {
                    @PacketType(1) @ProtocolMessage data class A(val kind: Kind = Kind(1u), val x: UByte) : Test
                    @PacketType(2) @ProtocolMessage data class B(val kind: Kind = Kind(2u), val x: UByte) : Test
                }
                """.trimIndent(),
            )
        assertTrue("fun dispatchValueOf(firstByte: Int): Int" in code, code)
        assertTrue("Kind((firstByte and 0xFF).toUByte()).id" in code, code)
        assertTrue("1, 2 -> true" in code, code)
    }

    @Test
    fun `two byte discriminator has the value set but no dispatchValueOf`() {
        val code =
            generated(
                "TestCodec.kt",
                """
                package test
                import com.ditchoom.buffer.codec.annotations.DispatchOn
                import com.ditchoom.buffer.codec.annotations.DispatchValue
                import com.ditchoom.buffer.codec.annotations.PacketType
                import com.ditchoom.buffer.codec.annotations.ProtocolMessage

                @JvmInline
                @ProtocolMessage
                value class Kind(val raw: UShort) {
                    @DispatchValue val id: Int get() = raw.toInt()
                }

                @DispatchOn(Kind::class)
                @ProtocolMessage
                sealed interface Test {
                    @PacketType(1) @ProtocolMessage data class A(val kind: Kind = Kind(1u.toUShort()), val x: UByte) : Test
                    @PacketType(2) @ProtocolMessage data class B(val kind: Kind = Kind(2u.toUShort()), val x: UByte) : Test
                }
                """.trimIndent(),
            )
        assertTrue("fun isDispatchValue(value: Int): Boolean" in code, code)
        assertFalse("dispatchValueOf" in code, code)
    }

    private fun generated(
        file: String,
        @Language("kotlin") source: String,
    ): String {
        val compilation =
            KotlinCompilation().apply {
                sources = listOf(SourceFile.kotlin("Test.kt", source))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp { symbolProcessorProviders += ProtocolMessageProcessorProvider() }
            }
        val result = compilation.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        return compilation.kspSourcesDir
            .walkTopDown()
            .first { it.isFile && it.name == file }
            .readText()
    }
}
