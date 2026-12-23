package com.ditchoom.buffer

import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.MethodNode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No loop of this module is written `while (i + 8 <= length)`: C2 takes a loop for a counted one only when its condition
 * compares the counter itself ([wholeWords]). The other form cost `hashRange` up to 2.7 times its time, in some processes and
 * not in others (PERFORMANCE.md, "Word loops"), so it is looked for in the class files and not with a clock.
 *
 * The UTF-8 loops are left out: they step by blocks or by what they decoded, and a change there is judged on the text matrix.
 */
class WordLoopShapeTest {
    @Test
    fun noLoopComparesASumWithItsBound() {
        val source = BaseJvmBuffer::class.java.protectionDomain.codeSource
        val classes = File(source.location.toURI())
        val files = classes.walk().filter { it.extension == "class" && !it.name.startsWith("Utf8") }.toList()
        assertTrue(files.size > 100, "only ${files.size} class files in $classes")
        assertEquals(emptyList(), files.flatMap { sumsInLoops(it.readBytes()) }, "loops C2 does not count")
    }

    /** The check itself: it sees the form it is for, and leaves the counted one and a sum outside a loop alone. */
    @Test
    fun theCheckSeesTheFormItIsFor() {
        val file = checkNotNull(javaClass.getResourceAsStream("/${Sample::class.java.name.replace('.', '/')}.class"))
        assertEquals(listOf("Sample.summed"), file.use { sumsInLoops(it.readBytes()) }.map { it.substringAfterLast('$') })
    }

    private fun sumsInLoops(classFile: ByteArray): List<String> {
        val type = ClassNode().also { ClassReader(classFile).accept(it, ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES) }
        return type.methods.filter(::hasSummedLoop).map { "${type.name}.${it.name}" }
    }

    private fun hasSummedLoop(method: MethodNode): Boolean {
        val steps = method.instructions.filter { it.opcode >= 0 }
        return steps.indices.any { isSummedLoop(method, steps, it) }
    }

    /** `iload i; push a constant; iadd; iload bound; if_icmpgt exit`, with a jump back to it from below. */
    private fun isSummedLoop(
        method: MethodNode,
        steps: List<AbstractInsnNode>,
        at: Int,
    ): Boolean {
        if (at < 4 || steps[at].opcode != Opcodes.IF_ICMPGT) return false
        val summed =
            steps[at - 1].opcode == Opcodes.ILOAD &&
                steps[at - 2].opcode == Opcodes.IADD &&
                steps[at - 3].opcode in CONSTANTS &&
                steps[at - 4].opcode == Opcodes.ILOAD
        val head = method.instructions.indexOf(steps[at - 4])
        return summed &&
            steps.drop(at).any { step ->
                step is JumpInsnNode && step.opcode == Opcodes.GOTO && method.instructions.indexOf(step.label) in (head - LABELS)..head
            }
    }

    private class Sample {
        fun summed(length: Int): Int {
            var sum = 0
            var i = 0
            while (i + 8 <= length) {
                sum += i
                i += 8
            }
            return sum
        }

        fun counted(length: Int): Int {
            val words = wholeWords(length, Long.SIZE_BYTES)
            var sum = 0
            var i = 0
            while (i < words) {
                sum += i
                i += 8
            }
            return sum
        }

        fun once(
            at: Int,
            length: Int,
        ): Int = if (at + 8 <= length) 1 else 0
    }

    private companion object {
        /** iconst_0 to iconst_5, bipush, sipush. */
        val CONSTANTS = (Opcodes.ICONST_0..Opcodes.ICONST_5) + Opcodes.BIPUSH + Opcodes.SIPUSH

        /** How many labels and line numbers may lie between the jump's target and the first load. */
        const val LABELS = 4
    }
}
