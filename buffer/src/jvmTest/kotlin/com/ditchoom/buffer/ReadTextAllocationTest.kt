package com.ditchoom.buffer

import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `readText` allocates the result String and nothing else in steady state, on every JVM buffer
 * kind and script. The yardstick is the JDK building the same String from a `char[]` (the
 * constructor the decode ends in), so JDK-internal work inside that constructor is charged to
 * both sides alike and anything readText adds — a buffer view, a staging array — shows up.
 */
class ReadTextAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean

    private val texts =
        listOf(
            "ascii" to "sensors/building-7/floor-3/room-12/temperature",
            "latin1" to "Größe café façade naïve résumé",
            "latin2" to "Zażółć gęślą jaźń Łódź",
            "cjk3" to "传感器/七号楼/三层/十二号房间/温度",
            "emoji4" to "😀🎉👍🚀",
        )

    private val kinds =
        listOf<Pair<String, (Int) -> PlatformBuffer>>(
            "managed" to { n -> BufferFactory.managed().allocate(n.bytes) },
            "default" to { n -> BufferFactory.Default.allocate(n.bytes) },
            "deterministic" to { n -> BufferFactory.deterministic().allocate(n.bytes) },
        )

    /** Escapes every result, so escape analysis cannot drop part of one side's allocation. */
    private val sink = arrayOfNulls<Any>(16)

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private fun bytesPerCall(block: () -> Any): Long {
        val calls = 2_000
        var best = Long.MAX_VALUE
        repeat(8) {
            val before = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            for (i in 0 until calls) sink[i and 15] = block()
            val after = threadBean.getThreadAllocatedBytes(Thread.currentThread().id)
            best = minOf(best, (after - before) / calls)
        }
        return best
    }

    @Test
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    fun readTextAllocatesOnlyTheResultString() {
        for ((script, unit) in texts) {
            for (repeat in listOf(1, 12, 400)) {
                val text = unit.repeat(repeat)
                val bytes = text.encodeToByteArray()
                val chars = text.toCharArray()
                for ((kind, allocate) in kinds) {
                    val buffer = allocate(bytes.size)
                    buffer.writeBytes(bytes)
                    buffer.resetForRead()
                    val decoded = {
                        buffer.position(0)
                        buffer.readText(bytes.size, Utf8.Lenient)
                    }
                    assertEquals(text, decoded(), "[$script x$repeat/$kind]")
                    repeat(20_000) { val _ = decoded() } // warm up to the compiled steady state
                    val yardstick = bytesPerCall { String(chars, 0, chars.size) }
                    val actual = bytesPerCall { decoded() }
                    assertTrue(
                        actual <= yardstick,
                        "readText allocated $actual B/call vs $yardstick B for the String alone " +
                            "[$script x$repeat/$kind]",
                    )
                }
            }
        }
    }

    @Test
    fun concurrentReadersOnSeparateBuffersEachGetTheirOwnText() {
        // Per-thread decode state: interleaved readers of different scripts and sizes on many
        // threads never see each other's bytes.
        val threads = 8
        val pool = Executors.newFixedThreadPool(threads)
        val start = CountDownLatch(1)
        val failures = java.util.concurrent.ConcurrentLinkedQueue<String>()
        try {
            val futures =
                (0 until threads).map { t ->
                    pool.submit {
                        val (_, unit) = texts[t % texts.size]
                        val text = unit.repeat(1 + t * 37)
                        val bytes = text.encodeToByteArray()
                        val factory = if (t % 2 == 0) BufferFactory.Default else BufferFactory.managed()
                        val buffer = factory.allocate(bytes.size.bytes)
                        buffer.writeBytes(bytes)
                        start.await()
                        repeat(2_000) {
                            buffer.position(0)
                            val got = buffer.readText(bytes.size, Utf8.Strict)
                            if (got != text) failures.add("thread $t got ${got.take(20)}")
                        }
                    }
                }
            start.countDown()
            futures.forEach { it.get(60, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue(failures.isEmpty(), failures.take(5).joinToString())
    }
}
