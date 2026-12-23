@file:OptIn(InternalBufferApi::class, RawPoolApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.RawPoolApi
import com.ditchoom.buffer.pool.handleOf
import com.ditchoom.buffer.pool.segmentsRunSlice
import com.ditchoom.buffer.pool.segmentsRunWindow
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.FieldInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * No operation on a few bytes reads a volatile field or an atomic, whatever buffer it is called on. After such a read the
 * compiler has to load everything again that it held from the byte before: the buffer behind a wrapper, its memory, its limit.
 * A byte loop over a pooled buffer took 30 times as long for one volatile flag (PERFORMANCE.md, "Pooled buffers"). Read in the
 * class files, so neither the machine nor what the JIT decides this time has a part in the answer.
 *
 * Strict mode ([StrictBorrows]) is for tests and does use atomics: what runs only when it is on is not looked at.
 */
class NoVolatileReadPerByteTest {
    private val classes = HashMap<String, ClassNode>()

    @Test
    fun pooledBuffersAndTheirSlices() {
        BufferPool.io.acquire(SIZE.bytes).let { pooled ->
            check(pooled)
            val slice = pooled.slice()
            check(slice)
            (slice as PlatformBuffer).freeNativeMemory()
            (pooled as PlatformBuffer).freeNativeMemory()
        }
    }

    @Test
    fun rawPoolBuffers() {
        val raw = BufferPool.io.acquireRaw(SIZE.bytes)
        check(raw)
        BufferPool.io.releaseRaw(raw)
    }

    @Test
    fun runsOfAValue() {
        val chain = ChainedWriteBuffer(BufferPool.io)
        repeat(SIZE / Long.SIZE_BYTES) { chain.writeLong(0) }
        val segments = (chain.seal() as ChainSeal.Fits).segments
        segments.forEachRun {
            check(it)
            check(it.slice())
        }
        check(segmentsRunWindow(handleOf(segments), run = 0, consumed = 8))
        val kept = segmentsRunSlice(handleOf(segments), 0, 0, SIZE)
        check(kept)
        check(kept.slice())
        (kept as PlatformBuffer).freeNativeMemory()
        segments.close()
    }

    @Test
    fun plainBuffers() {
        for (factory in listOf(BufferFactory.managed(), BufferFactory.Default, BufferFactory.deterministic())) {
            val buffer = factory.allocate(SIZE.bytes)
            check(buffer)
            check(buffer.slice())
            buffer.freeNativeMemory()
        }
    }

    @Test
    fun lentViews() {
        val view = LoopView().apply { lend(BufferFactory.managed().allocate(SIZE.bytes)) }
        check(view)
        check(view.slice())
        ReadView().over(BufferFactory.managed().allocate(SIZE.bytes), 0, SIZE) {
            check(it)
            check(it.slice())
        }
    }

    /** The check itself: it sees a volatile read behind a call, and does not see one that only strict mode reaches. */
    @Test
    fun theCheckSeesAVolatileReadAndSkipsStrictMode() {
        assertEquals(listOf("Sample.flag"), found(Sample::class.java, "readByte").map { it.substringAfterLast('$') })
        assertEquals(emptyList(), found(Sample::class.java, "readShort"))
    }

    private fun check(buffer: ReadBuffer) {
        val reads = OPERATIONS.associateWith { found(buffer.javaClass, it) }.filterValues { it.isNotEmpty() }
        assertTrue(reads.isEmpty(), "${buffer.javaClass.name}: operations that read a volatile or an atomic: $reads")
    }

    /** Every volatile field and atomic that [operation] on a [type] reads, itself or through the methods it calls. */
    private fun found(
        type: Class<*>,
        operation: String,
    ): List<String> {
        val hits = LinkedHashSet<String>()
        val start = hierarchy(internalName(type)).flatMap { it.methods }.filter { it.name == operation }.distinctBy { it.desc }
        assertTrue(start.isNotEmpty(), "${type.name} has no $operation")
        val seen = HashSet<MethodNode>()
        val toRead = ArrayDeque(start)
        while (toRead.isNotEmpty()) {
            val method = toRead.removeFirst()
            if (!seen.add(method)) continue
            for (step in reachable(method)) {
                when {
                    step is FieldInsnNode && step.opcode in FIELD_READS && isVolatile(step) -> hits += "${step.owner}.${step.name}"
                    step is MethodInsnNode && isAtomic(step.owner) -> hits += "${step.owner}.${step.name}()"
                    // A call through an interface goes to the buffer behind this one, which has its own turn.
                    step is MethodInsnNode && step.opcode != Opcodes.INVOKEINTERFACE && isOurs(step.owner) ->
                        callee(internalName(type), step)?.let { toRead += it }
                }
            }
        }
        return hits.toList()
    }

    /** The instructions [method] can reach while strict mode is off. */
    private fun reachable(method: MethodNode): Set<AbstractInsnNode> {
        val seen = LinkedHashSet<AbstractInsnNode>()
        val toVisit = ArrayDeque(listOfNotNull(method.instructions.first))
        while (toVisit.isNotEmpty()) {
            val step = toVisit.removeFirst()
            if (!seen.add(step)) continue
            val afterStrict = (previousInstruction(step) as? FieldInsnNode)?.let { it.owner == STRICT && it.name == "enabled" } == true
            val next = step.next
            when {
                step is JumpInsnNode && afterStrict && step.opcode == Opcodes.IFEQ -> toVisit += step.label
                step is JumpInsnNode && afterStrict && step.opcode == Opcodes.IFNE -> next?.let { toVisit += it }
                step is JumpInsnNode -> {
                    toVisit += step.label
                    if (step.opcode != Opcodes.GOTO) next?.let { toVisit += it }
                }
                step is TableSwitchInsnNode -> toVisit += step.labels + step.dflt
                step is LookupSwitchInsnNode -> toVisit += step.labels + step.dflt
                step.opcode in ENDS -> Unit
                else -> next?.let { toVisit += it }
            }
        }
        return seen
    }

    private fun previousInstruction(step: AbstractInsnNode): AbstractInsnNode? =
        generateSequence(step.previous) { it.previous }.firstOrNull { it.opcode >= 0 }

    /** The method a call reaches: looked up from the buffer's own class when the call is on it, else from the class it names. */
    private fun callee(
        type: String,
        call: MethodInsnNode,
    ): MethodNode? {
        val own = call.opcode == Opcodes.INVOKEVIRTUAL && hierarchy(type).any { it.name == call.owner }
        return hierarchy(if (own) type else call.owner)
            .flatMap { it.methods }
            .firstOrNull { it.name == call.name && it.desc == call.desc && it.instructions.size() > 0 }
    }

    private fun isVolatile(read: FieldInsnNode): Boolean =
        isOurs(read.owner) &&
            hierarchy(read.owner)
                .flatMap { it.fields }
                .firstOrNull { it.name == read.name }
                ?.let { it.access and Opcodes.ACC_VOLATILE != 0 } == true

    private fun isAtomic(owner: String) = ATOMICS.any { owner.startsWith(it) }

    private fun isOurs(owner: String) = owner.startsWith("com/ditchoom/")

    /** [name] and the classes of ours it extends. */
    private fun hierarchy(name: String): List<ClassNode> =
        generateSequence(read(name)) { it.superName?.takeIf(::isOurs)?.let(::read) }.toList()

    private fun read(name: String): ClassNode =
        classes.getOrPut(name) {
            val file = checkNotNull(BufferPool::class.java.getResourceAsStream("/$name.class")) { "no class file of $name" }
            ClassNode().also { node -> file.use { ClassReader(it).accept(node, ClassReader.SKIP_DEBUG) } }
        }

    private fun internalName(type: Class<*>) = type.name.replace('.', '/')

    private class Sample {
        @Volatile
        private var flag = false

        fun readByte(): Byte = if (gone()) 1 else 0

        fun readShort(): Short = if (StrictBorrows.enabled && gone()) 1 else 0

        private fun gone(): Boolean = flag
    }

    private companion object {
        const val SIZE = 64

        val OPERATIONS =
            listOf("Byte", "Short", "Int", "Long", "Float", "Double").flatMap { listOf("read$it", if (it == "Byte") "get" else "get$it") } +
                listOf("getUnchecked", "getLongUnchecked", "position", "limit", "setLimit", "remaining", "hasRemaining")

        val STRICT = StrictBorrows::class.java.name.replace('.', '/')
        val FIELD_READS = setOf(Opcodes.GETFIELD, Opcodes.GETSTATIC)
        val ENDS = (Opcodes.IRETURN..Opcodes.RETURN).toSet() + Opcodes.ATHROW
        val ATOMICS = listOf("java/util/concurrent/atomic/", "kotlin/concurrent/atomics/", "java/lang/invoke/VarHandle")
    }
}
