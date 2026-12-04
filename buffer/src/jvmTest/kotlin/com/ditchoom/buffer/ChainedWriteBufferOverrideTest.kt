package com.ditchoom.buffer

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A [WriteBuffer] member the chain inherits runs the interface default against the chain, which
 * is either slow (a byte loop) or wrong (a default that seeks). Every inherited member is listed
 * here on purpose; a member added to [WriteBuffer] fails this test until the chain decides.
 *
 * Read from source: Kotlin compiles a delegating stub for every inherited default into the class,
 * so the class's own methods cannot tell an override from an inherited default.
 */
class ChainedWriteBufferOverrideTest {
    private val inheritedOnPurpose =
        setOf(
            // Route to the chain's own writeByte/Short/Int/Long and writeBytes fast paths.
            "writeUByte",
            "writeUShort",
            "writeUInt",
            "writeULong",
            "writeFloat",
            "writeDouble",
            "writeShorts",
            "writeInts",
            "writeLongs",
            "writeFloats",
            "writeDoubles",
            "writeNumberOfByteSize",
            // PositionBuffer derivations of position()/limit().
            "remaining",
            "hasRemaining",
        )

    @Test
    fun everyWriteBufferMemberIsOverriddenOrListed() {
        val source = File("src/commonMain/kotlin/com/ditchoom/buffer/pool/ChainedWriteBuffer.kt")
        assertTrue(source.exists(), "run from the buffer module directory")
        val text = source.readText()
        val overridden =
            Regex("""override (?:operator )?fun (?:<[^>]+> )?(\w+)""").findAll(text).map { it.groupValues[1] }.toSet() +
                Regex("""override val (\w+)""")
                    .findAll(text)
                    .map { "get" + it.groupValues[1].replaceFirstChar(Char::uppercase) }
                    .toSet()
        // Unsigned overloads carry a mangled JVM name (writeUInt-WZ4Q5Ns); `set` overloads share one name
        // and all reach the chain's set(index, byte).
        val missing =
            WriteBuffer::class.java.methods
                .filter { it.getAnnotation(Deprecated::class.java) == null && !it.isSynthetic }
                .map { it.name.substringBefore('-') }
                .filter { it !in overridden && it !in inheritedOnPurpose }
                .toSortedSet()
        assertEquals(emptySet(), missing)
    }
}
