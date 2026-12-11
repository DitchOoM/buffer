package com.ditchoom.buffer.codec.parity

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.codec.wire.WireDecodeException
import com.ditchoom.buffer.codec.wire.WireFailure
import com.ditchoom.buffer.writeBytes
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Every bridged `@ProtocolMessage` schema through its owned codec and its lent head codec: equal
 * bytes for random values, and the same outcome (equal values, or the same failure kind) for random,
 * mutated and truncated bodies. The schemas the lent path cannot express are the ledger, asserted
 * exactly against `parity-ledger.txt` (`-Dupdate.ledger=true` rewrites it).
 */
class ParityTest {
    private val factory = BufferFactory.Default

    @Test
    fun ledgerIsExactlyTheCheckedInList() {
        val file = File(System.getProperty("parity.ledger"))
        val text = ParityCases.ledger.joinToString("\n", postfix = "\n")
        if (System.getProperty("update.ledger") == "true") file.writeText(text)
        assertEquals(file.readText(), text, "the parity ledger changed; review it and rerun with -Dupdate.ledger=true")
    }

    @Test
    fun ownedAndLentEncodeTheSameBytes() {
        val failures = ArrayList<String>()
        for (case in cases()) {
            val r = Random(case.name.hashCode())
            repeat(VALUES) {
                val value = draw(case, r) ?: return@repeat
                runCatching { compareEncode(case, value) }.onFailure { failures += "${case.name}: $it" }
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size} encode mismatches:\n" + failures.distinct().take(40).joinToString("\n"))
    }

    @Test
    fun ownedAndLentDecodeToTheSameOutcome() {
        val failures = ArrayList<String>()
        var compared = 0
        val allowed = sortedMapOf<String, Int>()
        for (case in cases()) {
            val r = Random(case.name.hashCode() xor 0x5eed)
            repeat(VALUES) {
                val value = draw(case, r) ?: return@repeat
                val body = owned(case, value)
                for (bytes in variants(body, r)) {
                    compared++
                    val o = ownedOutcome(case, bytes)
                    val l = lentOutcome(case, bytes)
                    // The lent head checks every field's bounds before any field's content; the owned codec
                    // reads field by field. On bytes with a framing fault and a content fault, the lent path
                    // names the framing one: that is the one asymmetry allowed.
                    // Never a success against a failure, nor two different values.
                    val asymmetric = o != l && o is Outcome.Fails && o.kind != Kind.Length && l == Outcome.Fails(Kind.Length)
                    if (asymmetric) allowed[case.name] = (allowed[case.name] ?: 0) + 1
                    if (o != l && !asymmetric) failures += "${case.name} ${hex(bytes)}: owned $o, lent $l"
                }
            }
        }
        println("parity: ${ParityCases.all.size} schemas bridged, ${ParityCases.ledger.size} in the ledger, $compared decodes compared")
        println("parity: owned typed failure vs lent length fault, allowed ${allowed.values.sum()} times:")
        allowed.forEach { (name, n) -> println("  $name: $n") }
        if (failures.isNotEmpty()) fail("${failures.size} decode mismatches:\n" + failures.take(40).joinToString("\n"))
        assertTrue(compared > 0)
    }

    @Suppress("UNCHECKED_CAST")
    private fun cases(): List<ParityCase<Any>> = ParityCases.all as List<ParityCase<Any>>

    private fun <T : Any> draw(
        case: ParityCase<T>,
        r: Random,
    ): T? = runCatching { case.random(r) }.getOrNull()

    private fun <T : Any> owned(
        case: ParityCase<T>,
        value: T,
    ): ByteArray {
        val buffer = case.owned.encodeToPlatformBuffer(value, factory)
        return ByteArray(buffer.remaining()) { buffer[buffer.position() + it] }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> compareEncode(
        case: ParityCase<T>,
        value: T,
    ) {
        val body = owned(case, value)
        val size = case.lentWireSize(value)
        val out = factory.allocate(size.bytes)
        case.lentEncode(out, value)
        out.resetForRead()
        val lent = ByteArray(out.remaining()) { out[it] }
        assertEquals(size, lent.size, "wireSize")
        val header = headerOf(body.size)
        assertEquals(hex(header + body), hex(lent), "${case.name} $value")
    }

    private fun variants(
        body: ByteArray,
        r: Random,
    ): List<ByteArray> =
        buildList {
            add(body)
            if (body.isNotEmpty()) add(body.copyOf(r.nextInt(body.size)))
            add(body + byteArrayOf(r.nextInt().toByte()))
            repeat(MUTATIONS) {
                if (body.isNotEmpty()) {
                    add(body.copyOf().also { it[r.nextInt(it.size)] = r.nextInt().toByte() })
                }
            }
            add(r.nextBytes(r.nextInt(0, body.size + 4)))
        }

    private fun <T : Any> ownedOutcome(
        case: ParityCase<T>,
        bytes: ByteArray,
    ): Outcome {
        val buffer = wrap(bytes)
        return try {
            val v = case.owned.decode(buffer, DecodeContext.Empty)
            if (buffer.remaining() != 0) Outcome.Fails(Kind.Length) else Outcome.Decodes(v)
        } catch (e: Exception) {
            Outcome.Fails(ownedKind(e))
        }
    }

    private fun <T : Any> lentOutcome(
        case: ParityCase<T>,
        bytes: ByteArray,
    ): Outcome {
        val input = wrap(headerOf(bytes.size) + bytes)
        return try {
            val frame = case.lentPeek(input, ByteCount.MAX).fold({ it }, { error("needs $it") })
            Outcome.Decodes(case.lentDecode(input, frame))
        } catch (e: WireDecodeException) {
            Outcome.Fails(lentKind(e.failure))
        } catch (e: IllegalArgumentException) {
            // The schema type's own constructor refused the decoded value.
            Outcome.Fails(Kind.Refused)
        }
    }

    private fun wrap(bytes: ByteArray): ReadBuffer {
        val buffer = factory.allocate((maxOf(bytes.size, 1)).bytes)
        buffer.writeBytes(bytes)
        buffer.resetForRead()
        return buffer
    }

    private sealed interface Outcome {
        data class Decodes(
            val value: Any,
        ) : Outcome

        data class Fails(
            val kind: Kind,
        ) : Outcome
    }

    /** Failure kinds both paths can name: the bytes' length is wrong, or their text is not text. */
    private enum class Kind { Length, Text, Refused, Other }

    private fun lentKind(f: WireFailure): Kind =
        when (f) {
            is WireFailure.LengthMismatch, is WireFailure.IncompleteFrame -> Kind.Length
            is WireFailure.InvalidText -> Kind.Text
            else -> Kind.Other
        }

    private fun ownedKind(e: Exception): Kind {
        val s = (e::class.simpleName ?: "") + " " + e.message
        return when {
            e is IllegalArgumentException && e !is com.ditchoom.buffer.codec.DecodeException -> Kind.Refused
            e is IndexOutOfBoundsException || e is java.nio.BufferUnderflowException -> Kind.Length
            "Underflow" in s || "remaining" in s || "bounds" in s -> Kind.Length
            "UTF" in s || "Malformed" in s || "text" in s.lowercase() || e is java.nio.charset.CharacterCodingException -> Kind.Text
            else -> Kind.Other
        }
    }

    private fun headerOf(remaining: Int): ByteArray {
        val out = ArrayList<Byte>()
        out += 0x10.toByte()
        var v = remaining
        do {
            var b = v and 0x7F
            v = v ushr 7
            if (v != 0) b = b or 0x80
            out += b.toByte()
        } while (v != 0)
        return out.toByteArray()
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private companion object {
        const val VALUES = 64
        const val MUTATIONS = 4
    }
}
