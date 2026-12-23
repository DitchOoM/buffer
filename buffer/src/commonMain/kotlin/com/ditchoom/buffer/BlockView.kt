package com.ditchoom.buffer

/** Bytes lent to one block: refused once the block is over, and so is every slice taken from them. An object per block, never lent again. */
@InternalBufferApi
sealed interface BlockView : ReadBuffer {
    /** The block is over. */
    fun finish()

    /** Gives the view a cursor of its own, at the place it is at, for a lender about to move the memory's. Allocates a slice. */
    fun standAlone()
}

/** [bytes] for a block, from their position to their limit. The caller ends the view with [BlockView.finish]. */
@InternalBufferApi
fun blockViewOf(bytes: ReadBuffer): BlockView {
    var memory = bytes
    // The memory itself, behind every handle in front of it: a slice of a pooled handle holds a reference that nobody would give back.
    while (memory is CheckedBuffer) memory = memory.live()
    return if (memory is PlatformBuffer) BlockBuffer(memory) else BlockReadBuffer(memory)
}

/** The same indices and the same cursor over a slice of the memory. */
private fun ReadBuffer.withOwnCursor(): ReadBuffer = slice(0, limit(), byteOrder).also { it.position(position()) }

@OptIn(InternalBufferApi::class)
private class BlockBuffer(
    bytes: PlatformBuffer,
) : CheckedBuffer(bytes, Lender.Itself, FIRST_TURN),
    BlockView {
    override fun refuse(): Nothing = throw ViewGone()

    override fun finish() = endTurn()

    override fun standAlone() = standOn(live().withOwnCursor() as PlatformBuffer)

    override fun position(): Int = live().position()

    override fun limit(): Int = live().limit()

    override fun remaining(): Int = live().remaining()

    override fun hasRemaining(): Boolean = live().hasRemaining()

    override fun slice(byteOrder: ByteOrder): PlatformBuffer = SliceOfBlockBuffer(live().slice(byteOrder), this)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer = SliceOfBlockBuffer(live().slice(offset, length, byteOrder), this)

    /** Nothing: the bytes are the lender's. */
    override fun freeNativeMemory() = Unit
}

@OptIn(InternalBufferApi::class)
private class SliceOfBlockBuffer(
    bytes: PlatformBuffer,
    private val of: BlockBuffer,
) : CheckedBuffer(bytes, of, FIRST_TURN) {
    override fun refuse(): Nothing = throw ViewGone()

    override fun slice(byteOrder: ByteOrder): PlatformBuffer = SliceOfBlockBuffer(live().slice(byteOrder), of)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer = SliceOfBlockBuffer(live().slice(offset, length, byteOrder), of)

    override fun freeNativeMemory() = Unit
}

/** [BlockBuffer] over bytes that are not a [PlatformBuffer] (an Apple network chunk is read-only). */
@OptIn(InternalBufferApi::class)
private class BlockReadBuffer(
    bytes: ReadBuffer,
) : CheckedReadBuffer(bytes, Lender.Itself, FIRST_TURN),
    BlockView,
    ViewWrapper {
    override fun refuse(): Nothing = throw ViewGone()

    override fun viewed(): ReadBuffer = liveBytes()

    override fun finish() = endTurn()

    override fun standAlone() = standOn(liveBytes().withOwnCursor())

    override fun position(): Int = liveBytes().position()

    override fun limit(): Int = liveBytes().limit()

    override fun remaining(): Int = liveBytes().remaining()

    override fun hasRemaining(): Boolean = liveBytes().hasRemaining()

    override fun slice(byteOrder: ByteOrder): ReadBuffer = SliceOfBlockReadBuffer(liveBytes().slice(byteOrder), this)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer = SliceOfBlockReadBuffer(liveBytes().slice(offset, length, byteOrder), this)
}

@OptIn(InternalBufferApi::class)
private class SliceOfBlockReadBuffer(
    bytes: ReadBuffer,
    private val of: BlockReadBuffer,
) : CheckedReadBuffer(bytes, of, FIRST_TURN),
    ViewWrapper {
    override fun refuse(): Nothing = throw ViewGone()

    override fun viewed(): ReadBuffer = liveBytes()

    override fun slice(byteOrder: ByteOrder): ReadBuffer = SliceOfBlockReadBuffer(liveBytes().slice(byteOrder), of)

    override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): ReadBuffer = SliceOfBlockReadBuffer(liveBytes().slice(offset, length, byteOrder), of)
}
