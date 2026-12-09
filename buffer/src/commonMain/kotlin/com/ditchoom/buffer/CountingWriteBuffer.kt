package com.ditchoom.buffer

/**
 * A [WriteBuffer] that discards bytes and counts them. Backs the derived default of
 * [TextEncoder.size]: running an author's `encodeInto` against this sink yields exactly the
 * bytes their real write produces — size and write cannot disagree because they ARE the same
 * code path, minus the stores.
 *
 * Effectively unbounded ([limit] is `Int.MAX_VALUE`); absolute writes ([set]) do not move the
 * counter, matching real-buffer semantics where absolute writes do not advance position.
 */
@OptIn(InternalBufferApi::class)
internal class CountingWriteBuffer : WriteBuffer {
    private var count = 0

    init {
        // The text extensions reach a counter only through this, so a program that never builds one never links it.
        TextSinks.counting = CountingText
    }

    override val byteOrder: ByteOrder = ByteOrder.BIG_ENDIAN

    override fun position(): Int = count

    override fun position(newPosition: Int) {
        count = newPosition
    }

    override fun limit(): Int = Int.MAX_VALUE

    override fun setLimit(limit: Int) = Unit

    override fun resetForWrite() {
        count = 0
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        count++
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer = this

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        count += length
        return this
    }

    /** Counts [text] as lenient UTF-8, the same bytes `writeText(text, Utf8.Lenient)` writes. */
    fun countUtf8(text: CharSequence): Int {
        val size = Utf8TextEncoder.sizeSubstituting(text)
        count += size
        return size
    }

    override fun write(buffer: ReadBuffer) {
        val remaining = buffer.remaining()
        count += remaining
        buffer.position(buffer.position() + remaining)
    }

    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) {
        source.checkAbsoluteReadRange(sourceOffset, length)
        count += length
    }
}

/** The counter's end of [TextSinks]: the bytes lenient UTF-8 would take, counted and not written. */
@OptIn(InternalBufferApi::class)
internal object CountingText : ChainTextSink {
    override fun writeSubstituting(
        writer: WriteBuffer,
        text: CharSequence,
    ): Int = if (writer is CountingWriteBuffer) writer.countUtf8(text) else -1
}
