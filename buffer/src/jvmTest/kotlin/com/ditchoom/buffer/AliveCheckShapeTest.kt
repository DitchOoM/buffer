package com.ditchoom.buffer

import java.io.DataInputStream
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The shape of the use-after-free check that every data operation of a JVM buffer runs, in the class file, so that neither the
 * machine nor what the JIT decides this time has a part in the answer. Both rules were found with a scan that was up to twelve
 * times as slow (PERFORMANCE.md, "Scans on the JVM"):
 *
 * 1. A buffer whose memory is there makes no call: the only one sits behind the flag that says otherwise.
 * 2. The flag of the one object that all unmanaged buffers share is never read: the reference compare comes first.
 */
class AliveCheckShapeTest {
    private val check = methods(BaseJvmBuffer::class.java).getValue("checkAlive")

    @Test
    fun aBufferWhoseMemoryIsThereMakesNoCall() {
        val steps = steps(check)
        for ((index, step) in steps.withIndex()) {
            if (step.opcode !in INVOKES) continue
            // A field that is false (`getfield`, `ifeq`) branches past the call.
            val guarded =
                (1 until index).any {
                    steps[it].opcode == IFEQ && steps[it - 1].opcode == GETFIELD && steps[it].target > step.at
                }
            assertTrue(guarded, "the call at ${step.at} of checkAlive runs for a buffer whose memory is there: $steps")
        }
    }

    @Test
    fun theSharedUnmanagedObjectIsNotRead() {
        val opcodes = steps(check).map { it.opcode }
        assertEquals(
            listOf(ALOAD_0, GETFIELD, ASTORE_1, ALOAD_1, GETSTATIC, IF_ACMPEQ, ALOAD_1, GETFIELD, IFEQ),
            opcodes.take(9),
            "checkAlive compares the lifetime with the unmanaged one before it reads the flag",
        )
    }

    @Test
    fun theCheckAndItsGetterFitC2sInlineSize() {
        val getter = methods(BaseJvmBuffer::class.java).getValue("getByteBuffer")
        assertTrue(check.size <= MAX_INLINE_SIZE, "checkAlive is ${check.size} bytes of bytecode")
        assertTrue(getter.size <= MAX_INLINE_SIZE, "getByteBuffer is ${getter.size} bytes of bytecode")
    }

    /** One instruction: where it is, what it is, and where a branch goes. */
    private data class Step(
        val at: Int,
        val opcode: Int,
        val target: Int,
    )

    /** The instructions of a method made of loads, field reads, branches and calls; any other fails the test. */
    private fun steps(code: ByteArray): List<Step> {
        val steps = ArrayList<Step>()
        var at = 0
        while (at < code.size) {
            val opcode = code[at].toInt() and 0xFF
            val length = if (opcode in ONE_BYTE) 1 else 3
            assertTrue(opcode in ONE_BYTE || opcode in THREE_BYTES, "opcode $opcode at $at: checkAlive does more than it did")
            steps += Step(at, opcode, if (opcode in BRANCHES) at + ByteBuffer.wrap(code).getShort(at + 1) else -1)
            at += length
        }
        return steps
    }

    /** The bytecode of each method of [type] that has any, by name. */
    private fun methods(type: Class<*>): Map<String, ByteArray> {
        val resource = checkNotNull(type.getResourceAsStream("/${type.name.replace('.', '/')}.class")) { "no class file of $type" }
        return DataInputStream(resource.buffered()).use { it.readMethods() }
    }

    private fun DataInputStream.readMethods(): Map<String, ByteArray> {
        readFully(ByteArray(8)) // magic, version
        val names = readUtf8Constants()
        readFully(ByteArray(6)) // access, this, super
        readFully(ByteArray(2 * readUnsignedShort())) // interfaces
        repeat(readUnsignedShort()) { readMember(names) } // fields
        return List(readUnsignedShort()) { readMember(names) }.filter { it.second.isNotEmpty() }.toMap()
    }

    /** The UTF-8 constants by index; every other constant is skipped by its size (JVMS table 4.4). */
    private fun DataInputStream.readUtf8Constants(): Map<Int, String> {
        val names = HashMap<Int, String>()
        val count = readUnsignedShort()
        var index = 1
        while (index < count) {
            var slots = 1
            when (val tag = readUnsignedByte()) {
                1 -> names[index] = readUTF()
                7, 8, 16, 19, 20 -> readFully(ByteArray(2))
                15 -> readFully(ByteArray(3))
                3, 4, 9, 10, 11, 12, 17, 18 -> readFully(ByteArray(4))
                5, 6 -> {
                    readFully(ByteArray(8))
                    slots = 2
                }
                else -> error("constant tag $tag")
            }
            index += slots
        }
        return names
    }

    /** One field or method: its name and the bytecode of its Code attribute, empty without one. */
    private fun DataInputStream.readMember(names: Map<Int, String>): Pair<String, ByteArray> {
        readUnsignedShort() // access
        val name = names.getValue(readUnsignedShort())
        readUnsignedShort() // descriptor
        var code = ByteArray(0)
        repeat(readUnsignedShort()) {
            val attribute = names.getValue(readUnsignedShort())
            val body = ByteArray(readInt())
            readFully(body)
            // max_stack and max_locals, the code's length, the code.
            if (attribute == "Code") code = body.copyOfRange(8, 8 + ByteBuffer.wrap(body).getInt(4))
        }
        return name to code
    }

    private companion object {
        const val MAX_INLINE_SIZE = 35

        const val ALOAD_0 = 0x2A
        const val ALOAD_1 = 0x2B
        const val ASTORE_1 = 0x4C
        const val IFEQ = 0x99
        const val IFNE = 0x9A
        const val IF_ACMPEQ = 0xA5
        const val IF_ACMPNE = 0xA6
        const val RETURN = 0xB1
        const val GETSTATIC = 0xB2
        const val GETFIELD = 0xB4

        /** invokevirtual, invokespecial, invokestatic. */
        val INVOKES = 0xB6..0xB8
        val BRANCHES = setOf(IFEQ, IFNE, IF_ACMPEQ, IF_ACMPNE)
        val ONE_BYTE = setOf(ALOAD_0, ALOAD_1, ASTORE_1, RETURN)
        val THREE_BYTES = BRANCHES + INVOKES + setOf(GETSTATIC, GETFIELD)
    }
}
