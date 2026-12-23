@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * A buffer whose native memory was freed is refused by every bulk function that reaches memory by address, as the receiver and
 * as the other operand, through the library's own bodies (a [BufferWrapper] that takes the defaults, the path of every
 * implementer without an override) and through a slice cut before the free.
 */
class NativeFreedBulkTest {
    private val size = 256

    /** Takes the library's default body of every bulk function over the memory of [inner], the way an implementer without overrides does. */
    private class DefaultPath(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        override fun wrapped(): PlatformBuffer = inner

        override fun contentEquals(other: ReadBuffer): Boolean = super<PlatformBuffer>.contentEquals(other)

        override fun mismatch(other: ReadBuffer): Int = super<PlatformBuffer>.mismatch(other)

        override fun indexOf(byte: Byte): Int = super<PlatformBuffer>.indexOf(byte)

        override fun fill(value: Byte): WriteBuffer = super<PlatformBuffer>.fill(value)

        override fun xorMask(
            mask: Int,
            maskOffset: Int,
        ) = super<PlatformBuffer>.xorMask(mask, maskOffset)
    }

    private class Operation(
        val name: String,
        val run: (PlatformBuffer, PlatformBuffer) -> Unit,
    )

    private fun fresh(factory: BufferFactory): PlatformBuffer {
        val b = factory.allocate(size.bytes)
        for (i in 0 until size) b.writeByte((i % 100 + 1).toByte())
        b.resetForRead()
        return b
    }

    // `a` is the receiver and `b` the other operand: one of them is freed.
    private val operations =
        listOf(
            Operation("contentEquals") { a, b -> a.contentEquals(b) },
            Operation("mismatch") { a, b -> a.mismatch(b) },
            Operation("regionEquals") { a, b -> a.regionEquals(0, b, 0, size) },
            Operation("indexOf(Byte)") { a, _ -> a.indexOf(0x7F) },
            Operation("indexOf(Short)") { a, _ -> a.indexOf(0x7172.toShort()) },
            Operation("indexOf(Int)") { a, _ -> a.indexOf(0x71727374) },
            Operation("indexOf(Long)") { a, _ -> a.indexOf(0x7172737475767778L) },
            Operation("hashRange") { a, _ -> a.hashRange(0, size) },
            Operation("validateUtf8") { a, _ -> a.validateUtf8(0, size) },
            Operation("readText(proof)") { a, _ -> a.readText(Utf8Checked(size)) },
            Operation("fill") { a, _ ->
                a.resetForWrite()
                a.fill(7)
            },
            Operation("xorMask") { a, _ ->
                a.resetForWrite()
                a.setLimit(size)
                a.xorMask(0x01020304)
            },
        )

    private val factories = listOf("Default" to BufferFactory.Default, "deterministic" to BufferFactory.deterministic())

    private fun assertRefused(
        what: String,
        run: () -> Unit,
    ) {
        assertFailsWith<IllegalStateException>(what) { run() }
    }

    @Test
    fun aFreedReceiverIsRefused() {
        for ((kind, factory) in factories) {
            for (op in operations) {
                val freed = fresh(factory)
                val live = fresh(BufferFactory.managed())
                val sliceParent = fresh(factory)
                val cut = sliceParent.slice(0, size) as PlatformBuffer
                freed.freeNativeMemory()
                sliceParent.freeNativeMemory()
                if (freed !is CloseableBuffer) continue
                assertRefused("$kind: ${op.name} on a freed receiver") { op.run(freed, live) }
                assertRefused("$kind: ${op.name} on the default body over a freed receiver") { op.run(DefaultPath(freed), live) }
                assertRefused("$kind: ${op.name} on a slice of a freed parent") { op.run(cut, live) }
                assertRefused("$kind: ${op.name} on the default body over a slice of a freed parent") { op.run(DefaultPath(cut), live) }
            }
        }
    }

    @Test
    fun aFreedOtherOperandIsRefused() {
        for ((kind, factory) in factories) {
            for (op in operations.take(3)) {
                val freed = fresh(factory)
                val parent = fresh(factory)
                val cut = parent.slice(0, size) as PlatformBuffer
                freed.freeNativeMemory()
                parent.freeNativeMemory()
                if (freed !is CloseableBuffer) continue
                val receivers = listOf(fresh(BufferFactory.managed()), fresh(factory), DefaultPath(fresh(BufferFactory.managed())))
                for (receiver in receivers) {
                    assertRefused("$kind: ${op.name} with a freed other operand") { op.run(receiver, freed) }
                    assertRefused("$kind: ${op.name} with a slice of a freed parent as the other operand") { op.run(receiver, cut) }
                }
            }
        }
    }
}
