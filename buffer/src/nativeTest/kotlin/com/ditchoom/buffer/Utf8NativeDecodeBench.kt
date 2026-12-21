@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)
@file:Suppress("MagicNumber")

package com.ditchoom.buffer

import kotlinx.cinterop.toKString
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.TimeSource

/**
 * Native twin of Utf8TextMatrixBenchmark's decode rows (readText Lenient / Strict and readText(proof)) on native memory.
 * Runs only with BUFFER_BENCH=1, so the normal test run stays fast. Output lines:
 *
 *   NATIVEBENCH op=lenient content=cjk chars=1024 bytes=3072 ns_per_op=NNN
 *
 * Run with: BUFFER_BENCH=1 ./gradlew :buffer:macosArm64Test --tests "*.Utf8NativeDecodeBench"
 */
class Utf8NativeDecodeBench {
    private fun fill(
        unit: String,
        n: Int,
    ) = buildString { while (length < n) append(unit) }.substring(0, n)

    @Test
    fun decodeRows() {
        if (getenv("BUFFER_BENCH")?.toKString() != "1") return
        val contents =
            listOf(
                "ascii" to { n: Int -> fill("abcdefghijklmnopqrstuvwxyz", n) },
                "cjk" to { n: Int -> fill("\u6f22\u5b57\u304b\u306a", n) },
                "emoji" to { n: Int -> fill("\uD83D\uDE00\uD83D\uDE80", n) },
                "mixed" to { n: Int -> fill("abc \u00e9\u20ac\uD83D\uDE00 ", n) },
            )
        for ((name, build) in contents) {
            for (chars in intArrayOf(16, 1024, 65536)) {
                val text = build(chars)
                val bytes = text.encodeToByteArray()
                val buffer = BufferFactory.deterministic().allocate(bytes.size.bytes)
                buffer.writeBytes(bytes)
                check(buffer.nativeMemoryAccess != null) { "bench needs native memory" }
                val proof = (Utf8Checked.of(buffer, 0, bytes.size) as Utf8Check.Valid).proof
                val iters = (4_000_000 / (bytes.size + 64)).coerceIn(30, 200_000)
                run("lenient", name, chars, bytes.size, iters) {
                    buffer.position(0)
                    assertEquals(text.length, buffer.readText(bytes.size, Utf8.Lenient).length)
                }
                run("strict", name, chars, bytes.size, iters) {
                    buffer.position(0)
                    assertEquals(text.length, buffer.readText(bytes.size, Utf8.Strict).length)
                }
                run("proof", name, chars, bytes.size, iters) {
                    buffer.position(0)
                    assertEquals(text.length, buffer.readText(proof).length)
                }
            }
        }
    }

    private inline fun run(
        op: String,
        content: String,
        chars: Int,
        bytes: Int,
        iters: Int,
        body: () -> Unit,
    ) {
        repeat(iters) { body() }
        var best = Long.MAX_VALUE
        repeat(5) {
            val mark = TimeSource.Monotonic.markNow()
            repeat(iters) { body() }
            val ns = mark.elapsedNow().inWholeNanoseconds / iters
            if (ns < best) best = ns
        }
        println("NATIVEBENCH op=$op content=$content chars=$chars bytes=$bytes ns_per_op=$best")
    }
}
