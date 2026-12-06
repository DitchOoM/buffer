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
 * A lent schema reads every annotation on a field or refuses it at compile time: an annotation the
 * field's kind does not read, or `@When` anywhere but on a field whose type owns its absence (or a
 * tag block), keyed to a Boolean property of an earlier scalar, is an error, never ignored. The
 * accepted vocabulary compiles, including a head whose stamp takes the full 32 bits.
 */
class LentPlacementValidatorTest {
    @Test
    fun refusesWhenOnAScalar() =
        refused(
            """
            @WireBytes(1) val flags: Flags
            @When("flags.hasName") @WireBytes(2) val id: Id
            """,
            "AckWire.id: @When is not supported on",
        )

    @Test
    fun refusesWhenOnLentText() =
        refused(
            """
            @WireBytes(1) val flags: Flags
            @When("flags.hasName") @LengthPrefixed(LengthPrefix.Short) @Lent @Text val name: LentText
            """,
            "a @When field's type owns its absence, and LentText has none",
        )

    @Test
    fun refusesWhenOnALaterField() =
        refused(
            """
            @When("flags.hasName") @LengthPrefixed(LengthPrefix.Short) @Lent @Text val name: Name
            @WireBytes(1) val flags: Flags
            """,
            "names no earlier @WireBytes scalar or @FlagBits field 'flags'",
        )

    @Test
    fun refusesWhenOnAPropertyThatIsNotBoolean() =
        refused(
            """
            @WireBytes(1) val flags: Flags
            @When("flags.raw") @LengthPrefixed(LengthPrefix.Short) @Lent @Text val name: Name
            """,
            "Flags has no Boolean property 'raw'",
        )

    @Test
    fun refusesAnAnnotationTheFieldDoesNotRead() =
        refused(
            """
            @NonZero @LengthPrefixed(LengthPrefix.Short) @Lent @Text val name: LentText
            """,
            "AckWire.name: @NonZero is not supported on",
        )

    @Test
    fun refusesAListThatIsNotLast() =
        refused(
            """
            @RemainingBytes @WireBytes(1) val ids: List<Id>
            @WireBytes(1) val flags: Flags
            """,
            "AckWire.ids: runs to the body's end, so it is the last field",
        )

    @Test
    fun compilesTheVocabulary() {
        val result =
            compile(
                """
                @WireBytes(1) val flags: Flags
                @When("flags.hasName") @LengthPrefixed(LengthPrefix.Short) @Lent @Text val name: Name
                @LengthPrefixed(LengthPrefix.Short) @Lent val blob: LentBytes
                @RemainingBytes @WireBytes(2) @NonZero val ids: List<Id>
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
    }

    /** A head of one scalar and a payload keeps 32 stamp bits: the stamp is the generation itself, no mask. */
    @Test
    fun compilesAFullWidthStamp() {
        val result =
            compile(
                """
                @WireBytes(1) val flags: Flags
                @RemainingBytes @Lent val payload: LentBytes
                """,
            )
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val head = result.outputDirectory.walk().any { it.name == "AckHead.class" }
        assertTrue(head, "no head class")
    }

    private fun refused(
        @Language("kotlin") fields: String,
        message: String,
    ) {
        val result = compile(fields)
        assertEquals(KotlinCompilation.ExitCode.COMPILATION_ERROR, result.exitCode, result.messages)
        assertTrue(result.messages.contains(message), result.messages)
    }

    private fun compile(fields: String): JvmCompilationResult =
        KotlinCompilation()
            .apply {
                sources = listOf(SourceFile.kotlin("Test.kt", SCHEMA.replace("FIELDS", fields.trimIndent())))
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp {
                    symbolProcessorProviders += ProtocolMessageProcessorProvider()
                }
            }.compile()

    private companion object {
        const val SCHEMA = """
package test

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.annotations.LengthPrefix
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.annotations.RemainingBytes
import com.ditchoom.buffer.codec.annotations.When
import com.ditchoom.buffer.codec.annotations.WireBytes
import com.ditchoom.buffer.codec.wire.DecodeFailures
import com.ditchoom.buffer.codec.wire.EncodeFailures
import com.ditchoom.buffer.codec.wire.Frame
import com.ditchoom.buffer.codec.wire.Lent
import com.ditchoom.buffer.codec.wire.LentBytes
import com.ditchoom.buffer.codec.wire.LentText
import com.ditchoom.buffer.codec.wire.NonZero
import com.ditchoom.buffer.codec.wire.Packet
import com.ditchoom.buffer.codec.wire.Text
import com.ditchoom.buffer.codec.wire.WireContract

enum class Message { Ack }

enum class WireFieldName { Length, Flags, Id, Ids, Name, Blob, Payload }

object Failures : DecodeFailures<Message, WireFieldName>

object Refusals : EncodeFailures<Message, WireFieldName>

class Id(val raw: Int)

class Flags(val raw: Int) {
    val hasName: Boolean get() = raw and 1 != 0
}

sealed interface Name {
    object Absent : Name
    class Present(val text: String) : Name
}

@WireContract(Id::class)
internal object IdWire {
    fun fromWire(raw: Int): Id = Id(raw)

    fun toWire(value: Id): Int = value.raw
}

@WireContract(Flags::class)
internal object FlagsWire {
    fun fromWire(raw: Int): Flags = Flags(raw)

    fun toWire(value: Flags): Int = value.raw
}

@WireContract(Name::class)
internal object NameWire {
    val Absent: Name get() = Name.Absent

    fun fromWire(text: String): Name = Name.Present(text)

    inline fun <R> fold(value: Name, absent: () -> R, present: (String) -> R): R =
        if (value is Name.Present) present(value.text) else absent()
}

@Frame(
    name = "Frames",
    messages = Message::class,
    fields = WireFieldName::class,
    failures = Failures::class,
    encodeFailures = Refusals::class,
    lengthField = "Length",
)
internal interface Root

@Packet(of = Root::class, type = 4, name = "Ack", message = "Ack", head = "AckHead")
internal interface AckWire {
FIELDS
}
"""
    }
}
