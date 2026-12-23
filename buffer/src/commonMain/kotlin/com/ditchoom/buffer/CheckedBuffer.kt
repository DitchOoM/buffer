package com.ditchoom.buffer

/**
 * What lends memory for a time, told apart by a number: whatever was lent keeps the [turn] it was lent in and is refused once that is over.
 *
 * A plain field, since every read of a [CheckedBuffer] asks it: a volatile read there makes the compiler load the buffer behind, its
 * memory and its limit again at each byte (PERFORMANCE.md, "Pooled buffers"). So a use that comes after the end, on the thread that ended
 * it or on one that learned of it, is refused; one that races it may be refused later.
 */
@InternalBufferApi
abstract class Lender {
    /** Moves on when what was lent so far ends. */
    var turn: Int = FIRST_TURN
        private set

    /** Everything lent until now is refused from here on. */
    fun endTurn() {
        turn++
    }

    /** For a buffer that lends itself its memory: it ends by its own hand alone. */
    object Itself : Lender()

    companion object {
        /**
         * The turn every lender starts in. For what is cut from a lender that ends once: it names this one and does not ask for [turn],
         * which another thread may have ended since the check that allowed the cut. What was cut would then belong to the turn after the
         * end, and never be refused.
         */
        const val FIRST_TURN: Int = 0
    }
}

/**
 * A buffer that stands in front of another one and may use it only for a time: until it was given back, freed, or its lending ended.
 *
 * Every member that touches bytes asks first whether that time is over, here and not in the subclass, which only says when it ends
 * ([end], or its [Lender]'s [Lender.endTurn]) and what is thrown then ([refuse]). There is no `ReadBuffer by inner` here, and there must be none in a
 * subclass: delegation forwards a member nobody thought of, unchecked, to memory that may be somebody else's by now. Written out, a new
 * abstract member of [ReadBuffer] does not compile until it is decided here; for a new one with a body `CheckedBufferMembersTest` asks.
 *
 * The check is a final function on fields of this class, so that a compiler that does not look at who the caller has (ART) puts it in line.
 *
 * Position, limit, capacity and byte order are numbers, not bytes: they are answered afterwards as well. A subclass whose position is
 * somebody else's by then refuses that too.
 */
@InternalBufferApi
abstract class CheckedReadBuffer protected constructor(
    private var bytes: ReadBuffer,
    lender: Lender,
    private var turnOfMine: Int,
) : Lender(),
    ReadBuffer {
    private val lender: Lender = if (lender === Itself) this else lender

    /** Throws what a use after the end gets, an [IllegalStateException]. */
    protected abstract fun refuse(): Nothing

    /** The buffer that holds the bytes, or [refuse]. */
    protected fun liveBytes(): ReadBuffer {
        if (lender.turn != turnOfMine) refuse()
        return bytes
    }

    /** Whether [liveBytes] answers. */
    protected val isLive: Boolean get() = lender.turn == turnOfMine

    /** The turn this one belongs to, for what is cut from it. */
    protected val lentIn: Int get() = turnOfMine

    /** This one is refused from here on; what was cut from it is not. */
    protected fun end() {
        turnOfMine = ENDED
    }

    /** This one may be used again, in the lender's turn of now. */
    protected fun begin() {
        turnOfMine = lender.turn
    }

    /** [begin] with other [bytes]. */
    protected fun beginWith(bytes: ReadBuffer) {
        this.bytes = bytes
        begin()
    }

    final override val byteOrder: ByteOrder get() = bytes.byteOrder

    override val generation: Int get() = bytes.generation

    override fun position(): Int = bytes.position()

    override fun limit(): Int = bytes.limit()

    override fun remaining(): Int = bytes.remaining()

    override fun hasRemaining(): Boolean = bytes.hasRemaining()

    final override fun position(newPosition: Int) = liveBytes().position(newPosition)

    final override fun setLimit(limit: Int) = liveBytes().setLimit(limit)

    final override fun resetForRead() = liveBytes().resetForRead()

    final override fun get(index: Int): Byte = liveBytes()[index]

    final override fun getUnchecked(index: Int): Byte = liveBytes().getUnchecked(index)

    final override fun getLongUnchecked(index: Int): Long = liveBytes().getLongUnchecked(index)

    final override fun getShort(index: Int): Short = liveBytes().getShort(index)

    final override fun getInt(index: Int): Int = liveBytes().getInt(index)

    final override fun getLong(index: Int): Long = liveBytes().getLong(index)

    final override fun getFloat(index: Int): Float = liveBytes().getFloat(index)

    final override fun getDouble(index: Int): Double = liveBytes().getDouble(index)

    final override fun readByte(): Byte = liveBytes().readByte()

    final override fun readShort(): Short = liveBytes().readShort()

    final override fun readInt(): Int = liveBytes().readInt()

    final override fun readLong(): Long = liveBytes().readLong()

    final override fun readFloat(): Float = liveBytes().readFloat()

    final override fun readDouble(): Double = liveBytes().readDouble()

    final override fun readByteArray(size: Int): ByteArray = liveBytes().readByteArray(size)

    final override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) = liveBytes().readInto(dst, offset, length)

    final override fun contentEquals(other: ReadBuffer): Boolean = liveBytes().contentEquals(other)

    final override fun mismatch(other: ReadBuffer): Int = liveBytes().mismatch(other)

    final override fun indexOf(byte: Byte): Int = liveBytes().indexOf(byte)

    /** The bytes are asked only when [other] has some: a debugger or a map may compare a handle that ended with anything. */
    override fun equals(other: Any?): Boolean = this === other || other is ReadBuffer && bufferEquals(liveBytes(), other)

    override fun hashCode(): Int = bufferHashCode(liveBytes())

    private companion object {
        /** No lender's turn: they count up from [FIRST_TURN]. */
        const val ENDED = -1
    }
}

/** [CheckedReadBuffer] in front of a buffer that is written to as well. */
@InternalBufferApi
abstract class CheckedBuffer protected constructor(
    private var memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
) : CheckedReadBuffer(memory, lender, turn),
    PlatformBuffer,
    BufferWrapper {
    /** The buffer that holds the bytes, or [refuse]. */
    fun live(): PlatformBuffer {
        if (!isLive) refuse()
        return memory
    }

    /** [begin] with other [memory]. */
    protected fun beginWith(memory: PlatformBuffer) {
        this.memory = memory
        super.beginWith(memory)
    }

    abstract override fun freeNativeMemory()

    final override fun wrapped(): PlatformBuffer = live()

    final override val capacity: Int get() = memory.capacity

    final override fun resetForWrite() = live().resetForWrite()

    final override fun writeByte(byte: Byte): WriteBuffer {
        live().writeByte(byte)
        return this
    }

    final override fun writeShort(short: Short): WriteBuffer {
        live().writeShort(short)
        return this
    }

    final override fun writeInt(int: Int): WriteBuffer {
        live().writeInt(int)
        return this
    }

    final override fun writeLong(long: Long): WriteBuffer {
        live().writeLong(long)
        return this
    }

    final override fun writeFloat(float: Float): WriteBuffer {
        live().writeFloat(float)
        return this
    }

    final override fun writeDouble(double: Double): WriteBuffer {
        live().writeDouble(double)
        return this
    }

    final override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        live().set(index, byte)
        return this
    }

    final override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        live().set(index, short)
        return this
    }

    final override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        live().set(index, int)
        return this
    }

    final override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        live().set(index, long)
        return this
    }

    final override fun set(
        index: Int,
        float: Float,
    ): WriteBuffer {
        live().set(index, float)
        return this
    }

    final override fun set(
        index: Int,
        double: Double,
    ): WriteBuffer {
        live().set(index, double)
        return this
    }

    final override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        live().writeBytes(bytes, offset, length)
        return this
    }

    final override fun write(buffer: ReadBuffer) = live().write(buffer)

    final override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = live().write(source, sourceOffset, length)

    final override fun set(
        index: Int,
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = live().set(index, source, sourceOffset, length)

    final override fun fill(value: Byte): WriteBuffer {
        live().fill(value)
        return this
    }

    final override fun fill(
        index: Int,
        length: Int,
        value: Byte,
    ): WriteBuffer {
        live().fill(index, length, value)
        return this
    }

    final override fun compact() = live().compact()

    final override fun moveWithin(
        from: Int,
        to: Int,
        length: Int,
    ) = live().moveWithin(from, to, length)

    final override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) = live().xorMask(mask, maskOffset)

    final override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) = live().xorMaskCopy(source, mask, maskOffset)
}
