package com.ditchoom.buffer

/**
 * What lends memory for a time, told apart by a number: whatever was lent keeps the [turn] it was lent in and is refused once that is over.
 *
 * A plain field, since every read of a [CheckedBuffer] asks it: a volatile read there makes the compiler load the buffer behind, its
 * memory and its limit again at each byte (PERFORMANCE.md, "Pooled buffers"). So a use that comes after the end, on the thread that ended
 * it or on one that learned of it, is refused; one that races it may be refused later.
 */
@InternalBufferApi
abstract class Lender(
    turn: Int = FIRST_TURN,
) {
    /** Moves on when what was lent so far ends. A lender that is used again and again stops being used before this wraps. */
    var turn: Int = turn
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

/** What a [lender] lends for a time: the turn it belongs to, and whether that is over. It may lend on what it was lent. */
@InternalBufferApi
abstract class Lent internal constructor(
    lender: Lender,
    private var turnOfMine: Int,
    /** Where this one's own turns start, as the lender of what is cut from it. */
    ownTurn: Int,
) : Lender(ownTurn) {
    /** Who lent the bytes: this one itself, when it ends by its own hand. */
    protected val lender: Lender = if (lender === Itself) this else lender

    /** Throws what a use after the end gets, an [IllegalStateException]. */
    protected abstract fun refuse(): Nothing

    /** Whether the bytes may be used now. */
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

    /** Refuses unless [isLive]: final and in line, so that each member of a buffer asks two plain fields and calls nothing. */
    protected fun checkLive() {
        if (!isLive) refuse()
    }

    /** By content while both last. One that ended equals itself alone: a debugger or a map may compare it with anything. */
    internal fun equalsBytes(
        bytes: ReadBuffer,
        other: Any?,
    ): Boolean =
        when {
            this === other -> true
            !isLive || other !is ReadBuffer -> false
            other is Lent && !other.isLive -> false
            else -> bufferEquals(bytes, other)
        }

    internal fun hashOfBytes(bytes: ReadBuffer): Int = if (isLive) bufferHashCode(bytes) else 0

    private companion object {
        /** No lender's turn: they count up from [FIRST_TURN]. */
        const val ENDED = -1
    }
}

/**
 * A buffer that stands in front of another one and may use it only for a time: until it was given back, freed, or its lending ended.
 *
 * Every member that touches bytes asks first whether that time is over, here and not in the subclass, which only says when it ends
 * ([end], or its [Lender]'s [Lender.endTurn]) and what is thrown then ([refuse]). There is no `ReadBuffer by inner` here, and there must be none in a
 * subclass: every member is decided here. Written out, a new
 * abstract member of [ReadBuffer] does not compile until it is decided here; for a new one with a body `CheckedBufferMembersTest` asks.
 *
 * The check is a final function on fields of [Lent], so that a compiler that does not look at who the caller has (ART) puts it in line.
 *
 * Position, limit, capacity and byte order are numbers, not bytes: they are answered afterwards as well. A subclass whose position is
 * the memory's own refuses that too.
 *
 * [CheckedBuffer] is the same in front of a buffer that is written to as well. It is not a subclass: a handle would hold its memory in
 * two fields, one for each type, and a cast at every write is not free on ART.
 */
@InternalBufferApi
abstract class CheckedReadBuffer protected constructor(
    private var bytes: ReadBuffer,
    lender: Lender,
    turn: Int,
) : Lent(lender, turn, FIRST_TURN),
    ReadBuffer {
    /** The same bytes through [other], which has a cursor of its own. */
    internal fun standOn(other: ReadBuffer) {
        bytes = other
    }

    /** The buffer that holds the bytes, or [refuse]. */
    protected fun liveBytes(): ReadBuffer {
        checkLive()
        return bytes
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

    override fun equals(other: Any?): Boolean = equalsBytes(bytes, other)

    override fun hashCode(): Int = hashOfBytes(bytes)
}

/** [CheckedReadBuffer], in front of a buffer that is written to as well. */
@InternalBufferApi
abstract class CheckedBuffer protected constructor(
    memory: PlatformBuffer,
    lender: Lender,
    turn: Int,
    ownTurn: Int = FIRST_TURN,
) : Lent(lender, turn, ownTurn),
    PlatformBuffer,
    BufferWrapper {
    /** The buffer that holds the bytes, unchecked: what gives it back or cuts it after [live] said yes. */
    protected var memory: PlatformBuffer = memory
        private set

    /** The same bytes through [other], which has a cursor of its own. */
    internal fun standOn(other: PlatformBuffer) {
        memory = other
    }

    /** The buffer that holds the bytes, or [refuse]. */
    fun live(): PlatformBuffer {
        checkLive()
        return memory
    }

    final override val byteOrder: ByteOrder get() = memory.byteOrder

    override val generation: Int get() = memory.generation

    override fun position(): Int = memory.position()

    override fun limit(): Int = memory.limit()

    override fun remaining(): Int = memory.remaining()

    override fun hasRemaining(): Boolean = memory.hasRemaining()

    final override fun position(newPosition: Int) = live().position(newPosition)

    final override fun setLimit(limit: Int) = live().setLimit(limit)

    final override fun resetForRead() = live().resetForRead()

    final override fun get(index: Int): Byte = live()[index]

    final override fun getUnchecked(index: Int): Byte = live().getUnchecked(index)

    final override fun getLongUnchecked(index: Int): Long = live().getLongUnchecked(index)

    final override fun getShort(index: Int): Short = live().getShort(index)

    final override fun getInt(index: Int): Int = live().getInt(index)

    final override fun getLong(index: Int): Long = live().getLong(index)

    final override fun getFloat(index: Int): Float = live().getFloat(index)

    final override fun getDouble(index: Int): Double = live().getDouble(index)

    final override fun readByte(): Byte = live().readByte()

    final override fun readShort(): Short = live().readShort()

    final override fun readInt(): Int = live().readInt()

    final override fun readLong(): Long = live().readLong()

    final override fun readFloat(): Float = live().readFloat()

    final override fun readDouble(): Double = live().readDouble()

    final override fun readByteArray(size: Int): ByteArray = live().readByteArray(size)

    final override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) = live().readInto(dst, offset, length)

    final override fun contentEquals(other: ReadBuffer): Boolean = live().contentEquals(other)

    final override fun mismatch(other: ReadBuffer): Int = live().mismatch(other)

    final override fun indexOf(byte: Byte): Int = live().indexOf(byte)

    override fun equals(other: Any?): Boolean = equalsBytes(memory, other)

    override fun hashCode(): Int = hashOfBytes(memory)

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
