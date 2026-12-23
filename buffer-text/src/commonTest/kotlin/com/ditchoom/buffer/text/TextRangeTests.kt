package com.ditchoom.buffer.text

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import kotlin.test.Test
import kotlin.test.assertEquals

/** Numbers and text read from a range end at the limit. */
class TextRangeTests {
    private val ranges =
        listOf<Pair<String, (ReadBuffer, Int, Int) -> Unit>>(
            "readFixedDecimalTenths" to { b, at, n -> b.readFixedDecimalTenths(at, n) },
            "readSignedInt" to { b, at, n -> b.readSignedInt(at, n) },
            "readDecimalAsLong" to { b, at, n -> b.readDecimalAsLong(at, n) },
        )

    private val lengths =
        listOf<Pair<String, (ReadBuffer, Int) -> Unit>>(
            "readFixedDecimalTenths" to { b, n -> b.readFixedDecimalTenths(n) },
            "readSignedInt" to { b, n -> b.readSignedInt(n) },
            "readText, ASCII" to { b, n -> b.readText(n, Charset.ASCII) },
            "readText, UTF-8" to { b, n -> b.readText(n, Charset.UTF8) },
        )

    @Test
    fun aRangePastTheLimitIsRefused() {
        val problems = ArrayList<String>()
        for ((kind, factory) in listOf("default" to BufferFactory.Default, "managed" to BufferFactory.managed())) {
            val buffer = factory.allocate(64.bytes)
            repeat(64) { buffer.writeByte('1'.code.toByte()) }

            fun attempt(
                call: String,
                run: () -> Unit,
            ) {
                buffer.position(0)
                buffer.setLimit(LIMIT)
                try {
                    run()
                    problems += "$kind: $call went through"
                } catch (_: RuntimeException) {
                }
                if (buffer.position() != 0) problems += "$kind: $call moved the position"
            }
            for ((at, n) in listOf(0 to LIMIT + 1, LIMIT - 1 to 2, LIMIT to 1, Int.MAX_VALUE to 1, 1 to Int.MAX_VALUE, -1 to 1, 0 to -1)) {
                for ((name, run) in ranges) attempt("$name($at, $n)") { run(buffer, at, n) }
            }
            for (n in listOf(LIMIT + 1, Int.MAX_VALUE, -1)) for ((name, run) in lengths) attempt("$name($n)") { run(buffer, n) }
            buffer.freeNativeMemory()
        }
        assertEquals(emptyList(), problems)
    }

    private companion object {
        const val LIMIT = 6
    }
}
