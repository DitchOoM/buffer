@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.byteSegmentsOfChunk
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.test.Test
import kotlin.test.assertEquals

/** A stream's reads, skips and peeks take what is there: a size below zero or over what is available is refused and takes nothing. */
class StreamRangeTests {
    private val sizes =
        listOf<Pair<String, (StreamProcessor, Int) -> Unit>>(
            "readBuffer" to { s, n -> s.readBuffer(n) },
            "readBufferScoped" to { s, n -> s.readBufferScoped(n) { remaining() } },
            "readSegments" to { s, n -> s.readSegments(n).close() },
            "skip" to { s, n -> s.skip(n) },
        )

    private val offsets =
        listOf<Pair<Int, (StreamProcessor, Int) -> Unit>>(
            1 to { s, at -> s.peekByte(at) },
            2 to { s, at -> s.peekShort(at) },
            4 to { s, at -> s.peekInt(at) },
            8 to { s, at -> s.peekLong(at) },
        )

    @Test
    fun aSizeThatIsNotThereIsRefused() {
        val problems = ArrayList<String>()
        for (parts in listOf(listOf(HELD), listOf(5, 7, HELD - 12))) {
            val pool = BufferPool(maxPoolSize = 8, defaultBufferSize = 64.bytes)
            val stream = StreamProcessor.create(pool)
            var value = 0
            for (part in parts) {
                val chunk = pool.acquire(64.bytes)
                repeat(64) { chunk.writeByte(0x5E) }
                chunk.position(0)
                repeat(part) { chunk.writeByte((value++).toByte()) }
                chunk.resetForRead()
                stream.append(byteSegmentsOfChunk(chunk))
            }

            fun attempt(
                call: String,
                run: () -> Unit,
            ) {
                try {
                    run()
                    problems += "$parts: $call went through"
                } catch (_: RuntimeException) {
                }
                if (stream.available() != HELD) problems += "$parts: $call left ${stream.available()}"
            }
            for (n in listOf(
                HELD + 1,
                64,
                Int.MAX_VALUE,
                -1,
                Int.MIN_VALUE,
            )) {
                for ((name, run) in sizes) attempt("$name($n)") { run(stream, n) }
            }
            for ((width, peek) in offsets) {
                for (at in listOf(HELD - width + 1, HELD, Int.MAX_VALUE, Int.MAX_VALUE - width + 1, -1, Int.MIN_VALUE)) {
                    attempt("a peek of $width at $at") { peek(stream, at) }
                }
            }
            for (i in 0 until HELD) assertEquals(i.toByte(), stream.readByte())
            stream.release()
        }
        assertEquals(emptyList(), problems)
    }

    private companion object {
        const val HELD = 24
    }
}
