package com.ditchoom.buffer.pool

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Charset
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import kotlin.jvm.JvmInline

/** Prototype stub: the API under test, not yet implemented. */
class ChainedWriteBuffer(
    private val pool: BufferPool,
    override val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN,
) : WriteBuffer {
    override fun setLimit(limit: Int): Unit = TODO()

    override fun limit(): Int = TODO()

    override fun position(): Int = TODO()

    override fun position(newPosition: Int): Unit = TODO()

    override fun resetForWrite(): Unit = TODO()

    override fun writeByte(byte: Byte): WriteBuffer = TODO()

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer = TODO()

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer = TODO()

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer = TODO()

    override fun write(buffer: ReadBuffer): Unit = TODO()

    fun reservePrefix(maxBytes: Int): PrefixSlot = TODO()

    fun bytesAfter(slot: PrefixSlot): Int = TODO()

    fun fillPrefix(
        slot: PrefixSlot,
        byteCount: Int,
        write: (WriteBuffer) -> Unit,
    ): Unit = TODO()

    fun segmentCount(): Int = TODO()

    fun forEachSegment(action: (ReadBuffer) -> Unit): Unit = TODO()

    fun release(): Unit = TODO()
}

@JvmInline
value class PrefixSlot internal constructor(
    internal val depth: Int,
)

sealed class ChainStateException : IllegalStateException() {
    class PrefixOutOfOrder : ChainStateException()

    class PrefixOpen : ChainStateException()

    class PrefixTooLarge : ChainStateException()

    class PrefixLengthMismatch : ChainStateException()
}
