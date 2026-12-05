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

/**
 * A value type's wire contract is an `internal object` declared with `@WireContract`: a public one
 * would publish the unchecked conversions it holds, so it is a compile error, and so are a field type
 * with no contract and two contracts for one type. Contracts on the value type's companion are not
 * read at all.
 */
class WireContractValidatorTest {
    @Test
    fun refusesAPublicContract() {
        val result = compile(CONTRACT.replace("internal object IdWire", "object IdWire"))
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(result.messages.contains("@WireContract IdWire is public: a contract is `internal`"), result.messages)
    }

    @Test
    fun refusesAContractThatIsNotAnObject() {
        val result = compile(CONTRACT.replace("internal object IdWire", "internal class IdWire"))
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(result.messages.contains("@WireContract IdWire: a contract is an `internal object`, not a CLASS"), result.messages)
    }

    @Test
    fun refusesAFieldTypeWithNoContract() {
        val result = compile("")
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(
            result.messages.contains("AckWire.id: test.Id has no wire contract; declare `@WireContract(Id::class) internal object`"),
            result.messages,
        )
    }

    @Test
    fun ignoresAContractOnTheCompanion() {
        val result = compile("", idCompanion = "companion object { fun fromWire(raw: Int) = Id(raw)\n fun toWire(value: Id) = value.raw }")
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(result.messages.contains("test.Id has no wire contract"), result.messages)
    }

    @Test
    fun refusesTwoContractsForOneType() {
        val result = compile(CONTRACT + "\n" + CONTRACT.replace("IdWire", "IdWire2"))
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode)
        assertTrue(result.messages.contains("@WireContract IdWire2: test.Id already has the contract IdWire"), result.messages)
    }

    private fun compile(
        @Language("kotlin") contract: String,
        idCompanion: String = "",
    ): JvmCompilationResult =
        KotlinCompilation()
            .apply {
                sources = listOf(SourceFile.kotlin("Test.kt", schema(idCompanion) + "\n" + contract))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp {
                    symbolProcessorProviders += ProtocolMessageProcessorProvider()
                }
            }.compile()

    private companion object {
        const val CONTRACT = """
@WireContract(Id::class)
internal object IdWire {
    fun fromWire(raw: Int): Id = Id(raw)

    fun toWire(value: Id): Int = value.raw
}
"""

        fun schema(idCompanion: String): String =
            """
            package test

            import com.ditchoom.buffer.codec.wire.Frame
            import com.ditchoom.buffer.codec.wire.Packet
            import com.ditchoom.buffer.codec.wire.Scalar
            import com.ditchoom.buffer.codec.wire.Width
            import com.ditchoom.buffer.codec.wire.WireContract

            enum class Message { Ack }

            enum class WireFieldName { Length, Id }

            object Failures

            class Id(val raw: Int) { $idCompanion }

            @Frame(
                name = "Frames",
                messages = Message::class,
                fields = WireFieldName::class,
                failures = Failures::class,
                encodeFailures = Failures::class,
                lengthField = "Length",
            )
            internal interface Root

            @Packet(of = Root::class, type = 4, name = "Ack", message = "Ack")
            internal interface AckWire {
                @Scalar(Width.U16)
                val id: Id
            }
            """.trimIndent()
    }
}
