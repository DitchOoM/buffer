package com.ditchoom.buffer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * In which order a fresh JVM initialises classes that need each other. Two threads that enter such a circle at different places wait for
 * each other for ever, so there may be only one way in. The JVM's own log of class initialisation says which one was taken.
 */
class FirstUseOrderTest {
    /** `MemorySegment` comes before the sessions, whatever a program uses first: see `ForeignMemory` of the JDK 21 tier. */
    @Test
    fun aProgramsFirstNativeMemoryBeginsWithMemorySegment() {
        if (System.getProperty("buffer.test.lane") != "ffm") return
        for (use in FirstUse.entries.filter { it.usesForeignMemory }) {
            val order = initialisedBy(use)
            val segment = order.indexOf("java/lang/foreign/MemorySegment")
            val session = order.indexOf("jdk/internal/foreign/MemorySessionImpl")
            assertTrue(segment >= 0 && session >= 0, "$use uses no foreign memory: $order")
            assertTrue(segment < session, "$use begins with ${order[session]}, not with MemorySegment")
        }
    }

    /** The states of the UTF-8 check are made by the machine, so the class of a state does not need the machine. */
    @Test
    fun aStateOfTheUtf8CheckDoesNotNeedItsMachine() {
        val order = initialisedBy(FirstUse.Utf8State)
        assertTrue("com/ditchoom/buffer/Utf8Progress\$Valid" in order, "$order")
        assertFalse("com/ditchoom/buffer/Utf8Machine" in order, "initialising Utf8Progress.Valid initialised Utf8Machine")
    }

    private fun initialisedBy(use: FirstUse): List<String> {
        val process =
            ProcessBuilder(
                File(System.getProperty("java.home"), "bin/java").path,
                "-Xlog:class+init=info",
                "-cp",
                System.getProperty("java.class.path"),
                FirstUseProgram::class.java.name,
                use.name,
            ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(0, process.waitFor(), output.takeLast(TAIL))
        return INITIALISING.findAll(output).map { it.groupValues[1] }.toList()
    }

    private companion object {
        val INITIALISING = Regex("""Initializing '([^']+)'""")
        const val TAIL = 2_000
    }
}

/** What a program does first. */
internal enum class FirstUse(
    val usesForeignMemory: Boolean = true,
    val run: () -> Unit,
) {
    SharedArena(run = { BufferFactory.deterministic().allocate(8.bytes).freeNativeMemory() }),
    ConfinedArena(run = { BufferFactory.deterministic(threadConfined = true).allocate(8.bytes).freeNativeMemory() }),
    DefaultBuffer(run = { BufferFactory.Default.allocate(8.bytes) }),
    Utf8State(usesForeignMemory = false, run = { Class.forName("com.ditchoom.buffer.Utf8Progress\$Valid") }),
}

/** The program of the JVM that [FirstUseOrderTest] starts. */
internal object FirstUseProgram {
    @JvmStatic
    fun main(args: Array<String>) = FirstUse.valueOf(args.single()).run()
}
