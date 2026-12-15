@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * The strict write validates while it encodes, in one pass. What that must not change: the bytes, the exception and its
 * index, and that a rejected write is invisible (position and limit as they were, the buffer still usable). Every position
 * a lone surrogate can take, in every buffer kind, a slice of it, and a text that is too long for the room.
 */
class StrictWriteOnePassTests {
    // Built from char codes: the Kotlin/JS compiler can rewrite an unpaired-surrogate literal to '?'.
    private val high = Char(0xD83D).toString()
    private val low = Char(0xDE00).toString()
    private val pair = high + low

    private val factories: List<Pair<String, BufferFactory>> =
        listOf(
            "default" to BufferFactory.Default,
            "managed" to BufferFactory.managed(),
            "deterministic" to BufferFactory.deterministic(),
        )

    private val padding = "abcdefgh"

    // text to the index of its first unpaired surrogate
    private val rejected: List<Pair<String, Int>> =
        listOf(
            high to 0,
            low to 0,
            high + "x" to 0,
            "x" + high to 1,
            "x" + low to 1,
            "ab" + high + "cd" to 2,
            "ab" + low + "cd" to 2,
            "あ" + high + "い" to 1,
            "é" + low to 1,
            "😀" + high to 2,
            "😀" + low to 2,
            low + high to 0,
            high + high to 0,
            high + high + low to 0,
            pair + high to 2,
            pair + low to 2,
            padding.repeat(64) + high + "tail" to 512,
            padding.repeat(64) + low to 512,
            padding.repeat(100) + "あ".repeat(100) + "😀".repeat(50) + low + "x" to 1000,
            "あ".repeat(300) + high to 300,
        )

    private val accepted: List<String> =
        listOf("", "a", padding, "é", "あ", pair, "x" + pair + "y", "�", "a�b", padding.repeat(100) + pair)

    private fun forEveryBuffer(
        size: Int,
        check: (name: String, buffer: PlatformBuffer) -> Unit,
    ) {
        for ((kind, factory) in factories) {
            check("$kind", factory.allocate(size.bytes))
            val outer = factory.allocate((size + 16).bytes)
            check("$kind slice", outer.slice(8, size))
        }
    }

    @Test
    fun everyLoneSurrogatePositionIsRejectedWithItsIndexAndNothingVisible() {
        for ((text, index) in rejected) {
            forEveryBuffer(text.length * 4 + 8) { name, buffer ->
                val limit = buffer.limit()
                val failure = assertFailsWith<MalformedTextException.UnpairedSurrogate>("$name ${text.length}") { buffer.writeText(text) }
                assertEquals(index, failure.charIndex, "$name: index of ${text.length} chars")
                assertEquals(0, buffer.position(), "$name: position")
                assertEquals(limit, buffer.limit(), "$name: limit")
                assertEquals(TextOutcome.Malformed(index), buffer.writeText(text, Utf8.Checked), "$name: checked")
                assertEquals(0, buffer.position(), "$name: position after checked")
                // The buffer is as it was: a well-formed write after the refusal lands from the start.
                buffer.writeText("ok")
                assertEquals(2, buffer.position(), "$name: usable after")
                buffer.resetForRead()
                assertEquals("ok", buffer.readText(2), name)
            }
        }
    }

    @Test
    fun aRejectionAfterAWriteLeavesThatWriteAlone() {
        forEveryBuffer(64) { name, buffer ->
            buffer.writeText("head")
            assertFailsWith<MalformedTextException.UnpairedSurrogate>(name) { buffer.writeText("あ" + high) }
            assertEquals(4, buffer.position(), name)
            buffer.writeText("tail")
            buffer.resetForRead()
            assertEquals("headtail", buffer.readText(8), name)
        }
    }

    @Test
    fun wellFormedTextIsTheLenientBytes() {
        for (text in accepted) {
            forEveryBuffer(text.length * 4 + 8) { name, strict ->
                strict.writeText(text)
                val lenient = BufferFactory.managed().allocate((text.length * 4 + 8).bytes)
                lenient.writeText(text, Utf8.Lenient)
                assertEquals(lenient.position(), strict.position(), "$name: ${text.length} chars")
                assertEquals(text.utf8Size(), strict.position(), "$name: utf8Size")
                for (i in 0 until strict.position()) assertEquals(lenient.get(i), strict.get(i), "$name byte $i")
            }
        }
    }

    @Test
    fun aTextTooLongForTheRoomOverflowsUnlessItAlsoHasAnUnpairedSurrogate() {
        val long = "あ".repeat(40)
        forEveryBuffer(16) { name, buffer ->
            assertFailsWith<BufferOverflowException>(name) { buffer.writeText(long) }
            assertEquals(0, buffer.position(), "$name: position after overflow")
            val failure = assertFailsWith<MalformedTextException.UnpairedSurrogate>(name) { buffer.writeText(long + high) }
            assertEquals(40, failure.charIndex, name)
            assertEquals(0, buffer.position(), "$name: position after the rejection")
            assertEquals(TextOutcome.Malformed(40), buffer.writeText(long + high, Utf8.Checked), name)
        }
    }

    @Test
    fun asciiThatJustFitsAndThatDoesNotBehaveAsBefore() {
        forEveryBuffer(8) { name, buffer ->
            buffer.writeText("12345678")
            assertEquals(8, buffer.position(), name)
            buffer.position(0)
            assertFailsWith<BufferOverflowException>(name) { buffer.writeText("123456789") }
            assertEquals(0, buffer.position(), name)
        }
    }
}
