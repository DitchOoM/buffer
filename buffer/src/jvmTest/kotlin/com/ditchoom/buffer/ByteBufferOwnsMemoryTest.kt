package com.ditchoom.buffer

import java.io.File
import java.lang.management.BufferPoolMXBean
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A ByteBuffer taken out of a buffer keeps the buffer's memory alive, whichever way it was taken and even when nothing else of
 * the buffer is kept.
 *
 * The JVM counts the native memory its buffers hold, for the whole process. So the cases run in a JVM of their own
 * ([KeptMemoryCases]), where nothing but their buffers is counted, and every number is exact.
 */
class ByteBufferOwnsMemoryTest {
    @Test
    fun byteBuffer() = keepsMemoryAlive(KeptMemoryCase.TheByteBuffer)

    @Test
    fun duplicate() = keepsMemoryAlive(KeptMemoryCase.ADuplicate)

    @Test
    fun sliceOfTheByteBuffer() = keepsMemoryAlive(KeptMemoryCase.ASliceOfTheByteBuffer)

    @Test
    fun readOnlyView() = keepsMemoryAlive(KeptMemoryCase.AReadOnlyView)

    @Test
    fun nativeData() = keepsMemoryAlive(KeptMemoryCase.NativeDataOfIt)

    @Test
    fun mutableNativeData() = keepsMemoryAlive(KeptMemoryCase.MutableNativeDataOfIt)

    @Test
    fun byteBufferOfASlice() = keepsMemoryAlive(KeptMemoryCase.TheByteBufferOfASlice)

    @Test
    fun byteBufferOfASliceOfASlice() = keepsMemoryAlive(KeptMemoryCase.TheByteBufferOfASliceOfASlice)

    @Test
    fun nativeDataOfASlice() = keepsMemoryAlive(KeptMemoryCase.NativeDataOfASlice)

    @Test
    fun byteBufferOfASharedBuffer() = keepsMemoryAlive(KeptMemoryCase.TheByteBufferOfASharedBuffer)

    /** The cases above test the JDK 21+ classes only where these are the ones that run: in `jvmFfmTest`. */
    @Test
    fun theFfmLaneRunsTheFfmBuffers() {
        if (System.getProperty("buffer.test.lane") == "ffm") {
            assertEquals("FfmAutoBuffer", answers[KeptMemoryCases.BUFFER_CLASS], "the JVM of the cases said: $answers")
        }
    }

    private fun keepsMemoryAlive(case: KeptMemoryCase) =
        assertEquals(KeptMemoryCases.KEPT, answers[case.name], "the JVM of the cases said: $answers")

    private companion object {
        /** What each case answered, by its name. */
        val answers: Map<String, String> by lazy {
            val process =
                ProcessBuilder(
                    File(System.getProperty("java.home"), "bin/java").path,
                    "-Xmx512m",
                    "-cp",
                    System.getProperty("java.class.path"),
                    KeptMemoryCases::class.java.name,
                ).redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText()
            check(process.waitFor() == 0) { "the JVM of the cases ended with ${process.exitValue()}:\n$output" }
            output.lines().filter { KeptMemoryCases.SAYS in it }.associate { line ->
                line.substringBefore(KeptMemoryCases.SAYS) to line.substringAfter(KeptMemoryCases.SAYS)
            }
        }
    }
}

/** A way to take a ByteBuffer out of a buffer of [factory]. */
internal enum class KeptMemoryCase(
    val factory: BufferFactory = BufferFactory.Default,
    val take: (PlatformBuffer) -> ByteBuffer,
) {
    TheByteBuffer(take = { it.jvm() }),
    ADuplicate(take = { it.jvm().duplicate() }),
    ASliceOfTheByteBuffer(take = { it.jvm().slice() }),
    AReadOnlyView(take = { it.jvm().asReadOnlyBuffer() }),
    NativeDataOfIt(take = { it.toNativeData().byteBuffer }),
    MutableNativeDataOfIt(take = { it.toMutableNativeData().byteBuffer }),
    TheByteBufferOfASlice(take = { it.slice().jvm() }),
    TheByteBufferOfASliceOfASlice(take = { it.slice().slice().jvm() }),
    NativeDataOfASlice(take = { it.slice().toNativeData().byteBuffer }),
    TheByteBufferOfASharedBuffer(BufferFactory.shared(), { it.jvm() }),
}

private fun PlatformBuffer.jvm(): ByteBuffer = (unwrapFully() as BaseJvmBuffer).byteBuffer

/**
 * The program of the JVM that [ByteBufferOwnsMemoryTest] starts. Each case keeps only a ByteBuffer of a few large buffers and lets the
 * collector run until no more than that memory is counted: then all of it must still be counted, and hold what was written.
 */
internal object KeptMemoryCases {
    const val SAYS = " says: "
    const val KEPT = "kept"
    const val BUFFER_CLASS = "BufferFactory.Default"

    private const val BUFFERS = 4
    private const val BUFFER_BYTES = 16 * 1024 * 1024
    private const val KEPT_BYTES = BUFFERS * BUFFER_BYTES
    private const val MOST_COLLECTIONS = 1_000
    private const val MARK: Byte = 0x5A
    private val direct: BufferPoolMXBean =
        ManagementFactory.getPlatformMXBeans(BufferPoolMXBean::class.java).first { it.name == "direct" }

    @JvmStatic
    fun main(args: Array<String>) {
        println(BUFFER_CLASS + SAYS + BufferFactory.Default.allocate(1.bytes)::class.java.simpleName)
        for (case in KeptMemoryCase.entries) println(case.name + SAYS + run(case))
    }

    private fun run(case: KeptMemoryCase): String {
        val kept = List(BUFFERS) { case.take(filled(case.factory)) }
        // Twice: what was unreachable in the first round has been given back by the end of the second.
        repeat(2) { if (!onlyTheKeptMemoryIsLeft()) return "${direct.memoryUsed} bytes are left after $MOST_COLLECTIONS collections" }
        val counted = direct.memoryUsed
        if (counted < KEPT_BYTES) return "given back while a ByteBuffer of it is held: $counted of $KEPT_BYTES bytes are left"
        val wrong = kept.sumOf { view -> (0 until BUFFER_BYTES step 4096).count { view.get(it) != MARK } }
        return if (wrong == 0) KEPT else "$wrong places do not hold what was written"
    }

    private fun filled(factory: BufferFactory): PlatformBuffer {
        val buffer = factory.allocate(BUFFER_BYTES.bytes)
        repeat(BUFFER_BYTES) { buffer.writeByte(MARK) }
        buffer.resetForRead()
        return buffer
    }

    /** Drops twice as much as is kept, so that a part of it alone is over the bound, and collects until less than one buffer of it is left. */
    private fun onlyTheKeptMemoryIsLeft(): Boolean {
        repeat(2 * BUFFERS) { BufferFactory.Default.allocate(BUFFER_BYTES.bytes) }
        repeat(MOST_COLLECTIONS) {
            System.gc()
            Thread.yield()
            if (direct.memoryUsed < KEPT_BYTES + BUFFER_BYTES) return true
        }
        return false
    }
}
