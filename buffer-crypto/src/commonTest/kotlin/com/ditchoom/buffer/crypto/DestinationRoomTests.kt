package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What writes into an app's buffer ends at its limit, with more of the same memory behind it, and refuses a buffer that is too short. */
class DestinationRoomTests {
    private class Output(
        val name: String,
        val size: Int,
        val write: (PlatformBuffer) -> Unit,
    )

    private fun input(size: Int = 32) =
        BufferFactory.Default.allocate(size.bytes).apply {
            repeat(size) { writeByte(it.toByte()) }
            resetForRead()
        }

    private val outputs =
        listOf(
            Output("sha256", 32) { sha256(input(), it) },
            Output("hmacSha256", 32) { hmacSha256(input(), input(), it) },
            Output("HKDF expand, one block", 20) { Hkdf.expandInto(input(), Info.None, 20, it) },
            Output("HKDF expand, three blocks", 70) { Hkdf.expandInto(input(), Info.None, 70, it) },
        )

    private fun chunk(factory: BufferFactory) = factory.allocate(CHUNK.bytes).also { b -> repeat(CHUNK) { b[it] = BEHIND } }

    @Test
    fun nothingIsWrittenBehindTheLimit() {
        for ((kind, factory) in listOf("default" to BufferFactory.Default, "managed" to BufferFactory.managed())) {
            for (output in outputs) {
                val dest = chunk(factory)
                dest.setLimit(START + output.size)
                dest.position(START)
                output.write(dest)
                assertEquals(START + output.size, dest.position(), "$kind: ${output.name}")
                dest.setLimit(CHUNK)
                for (i in START + output.size until CHUNK) assertEquals(BEHIND, dest[i], "$kind: ${output.name}, byte $i")

                val short = chunk(factory)
                short.setLimit(START + output.size - 1)
                short.position(START)
                assertFailsWith<IllegalArgumentException>("$kind: ${output.name}") { output.write(short) }
                short.setLimit(CHUNK)
                for (i in 0 until CHUNK) assertEquals(BEHIND, short[i], "$kind: ${output.name}, too short, byte $i")
            }
        }
    }

    @Test
    fun aLengthNoHkdfGivesIsRefusedAsALength() {
        for (length in listOf(-1, 255 * 32 + 1, Int.MAX_VALUE - 30, Int.MAX_VALUE)) {
            val refused =
                assertFailsWith<IllegalArgumentException>(
                    "$length",
                ) { Hkdf.expandInto(input(), Info.None, length, chunk(BufferFactory.Default)) }
            assertEquals(false, "dest" in refused.message.orEmpty(), "$length: ${refused.message}")
        }
    }

    private companion object {
        const val START = 8
        const val CHUNK = 256
        const val BEHIND: Byte = 0x5E
    }
}
