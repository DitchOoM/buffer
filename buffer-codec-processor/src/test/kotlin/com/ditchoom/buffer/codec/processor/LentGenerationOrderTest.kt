package com.ditchoom.buffer.codec.processor

import com.ditchoom.buffer.readText
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import com.tschuchort.compiletesting.configureKsp
import com.tschuchort.compiletesting.kspSourcesDir
import com.tschuchort.compiletesting.useKsp2
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Generated code is a function of the schemas, never of the order the compiler hands them over: KSP
 * visits files in filesystem order, which differs between hosts. The same schemas in any file order
 * generate byte-identical sources.
 */
class LentGenerationOrderTest {
    @Test
    fun generatedSourcesDoNotDependOnFileOrder() {
        val forward = generate(listOf(FIRST, SECOND, THIRD))
        val reversed = generate(listOf(THIRD, SECOND, FIRST))
        val shuffled = generate(listOf(SECOND, THIRD, FIRST))
        assertTrue(forward.isNotEmpty(), "the schemas generated nothing")
        assertEquals(forward, reversed, "reversing the file order changed the generated sources")
        assertEquals(forward, shuffled, "shuffling the file order changed the generated sources")
    }

    /** The packets go to files named by position, so the file order the compiler sees is the order given. */
    private fun generate(packets: List<String>): Map<String, String> {
        val files = listOf(SHARED) + packets.mapIndexed { i, text -> SourceFile.kotlin("Packet$i.kt", text) }
        val compilation =
            KotlinCompilation().apply {
                sources = files
                inheritClassPath = true
                messageOutputStream = System.out
                useKsp2()
                configureKsp { symbolProcessorProviders += ProtocolMessageProcessorProvider() }
            }
        val result = compilation.compile()
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        return compilation.kspSourcesDir
            .walkTopDown()
            .filter { it.isFile }
            .associate { it.relativeTo(compilation.kspSourcesDir).path to it.readText() }
    }

    private companion object {
        val SHARED =
            SourceFile.kotlin(
                "Shared.kt",
                """
package test

import com.ditchoom.buffer.codec.wire.DecodeFailures
import com.ditchoom.buffer.codec.wire.EncodeFailures
import com.ditchoom.buffer.codec.wire.Frame

enum class Message { One, Two, Three }

enum class WireFieldName { Length, Alpha, Beta, Gamma }

object Failures : DecodeFailures<Message, WireFieldName>

object Refusals : EncodeFailures<Message, WireFieldName>

@Frame(
    name = "Frames",
    messages = Message::class,
    fields = WireFieldName::class,
    failures = Failures::class,
    encodeFailures = Refusals::class,
    lengthField = "Length",
)
internal interface Root
""",
            )

        fun packet(
            type: Int,
            name: String,
            property: String,
            forbids: String,
        ) = """
package test

import com.ditchoom.buffer.codec.annotations.LengthPrefix
import com.ditchoom.buffer.codec.annotations.LengthPrefixed
import com.ditchoom.buffer.codec.wire.Lent
import com.ditchoom.buffer.codec.wire.LentText
import com.ditchoom.buffer.codec.wire.Packet
import com.ditchoom.buffer.codec.wire.Text

@Packet(of = Root::class, type = $type, name = "$name", message = "$name", head = "${name}Head")
internal interface ${name}Wire {
    @LengthPrefixed(LengthPrefix.Short) @Lent @Text(forbids = "$forbids") val $property: LentText
}
"""

        val FIRST = packet(1, "One", "alpha", "!")
        val SECOND = packet(2, "Two", "beta", "#")
        val THIRD = packet(3, "Three", "gamma", "%")
    }
}
