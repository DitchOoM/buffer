package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.utf8Size
import com.ditchoom.buffer.writeText

/** Writes one odd byte, then `count` longs `0, 1, 2, ...`, so the longs sit at every alignment against a link end. */
internal object LongRunCodec : Codec<Int> {
    override val wireSize: WireSize = WireSize.atLeast(0.bytes)

    override fun wireSize(
        value: Int,
        context: EncodeContext,
    ): WireSize = WireSize.exact((1 + 8 * value).bytes)

    override fun encode(
        buffer: WriteBuffer,
        value: Int,
        context: EncodeContext,
    ) {
        buffer.writeByte(0x5A)
        for (i in 0 until value) buffer.writeLong(i.toLong())
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Int {
        buffer.readByte()
        return buffer.remaining() / 8
    }
}

/** A 4-byte length written first and backfilled once the body of `value` bytes is out, as a length prefix is. */
internal object BackfilledPrefixCodec : Codec<Int> {
    override val wireSize: WireSize = WireSize.atLeast(4.bytes)

    override fun encode(
        buffer: WriteBuffer,
        value: Int,
        context: EncodeContext,
    ) {
        val start = buffer.position()
        buffer.writeInt(0)
        for (i in 0 until value) buffer.writeByte((i % 251).toByte())
        val end = buffer.position()
        buffer.position(start)
        buffer.writeInt(value)
        buffer.position(end)
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Int = buffer.readInt()
}

/** UTF-8 text of any length: from one byte a char to three, so the range is [WireSize.utf8] of the char count. */
internal object Utf8TextCodec : Codec<String> {
    override val wireSize: WireSize = WireSize.atLeast(0.bytes)

    override fun wireSize(
        value: String,
        context: EncodeContext,
    ): WireSize = WireSize.utf8(value.length)

    override fun encode(
        buffer: WriteBuffer,
        value: String,
        context: EncodeContext,
    ) {
        buffer.writeText(value)
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): String = buffer.readText(buffer.remaining())
}

/** A codec that fails after writing `value` bytes, counting how often it was asked to encode. */
internal class FailingCodec(
    private val failAfter: Int,
) : Codec<Int> {
    var encodes = 0
        private set

    override val wireSize: WireSize = WireSize.atLeast(0.bytes)

    override fun encode(
        buffer: WriteBuffer,
        value: Int,
        context: EncodeContext,
    ) {
        encodes++
        for (i in 0 until failAfter) buffer.writeByte(1)
        throw IllegalStateException("boom")
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Int = 0
}

/** `value` filler bytes after nothing, with the range its author declared: counts the encodes it is asked for. */
internal class FillerCodec(
    override val wireSize: WireSize,
    private val perValue: (Int) -> WireSize = { wireSize },
) : Codec<Int> {
    var encodes = 0
        private set

    override fun wireSize(
        value: Int,
        context: EncodeContext,
    ): WireSize = perValue(value)

    override fun encode(
        buffer: WriteBuffer,
        value: Int,
        context: EncodeContext,
    ) {
        encodes++
        for (i in 0 until value) buffer.writeByte((i % 127).toByte())
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): Int = buffer.remaining()
}

/** A string behind a 2-byte length: the frame's size is read from the prefix, and its [wireSize] bounds the declaration. */
internal class LengthPrefixedStringCodec(
    override val wireSize: WireSize,
) : Codec<String>,
    FrameDetector {
    override fun wireSize(
        value: String,
        context: EncodeContext,
    ): WireSize = WireSize.exact((2 + value.utf8Size()).bytes)

    override fun encode(
        buffer: WriteBuffer,
        value: String,
        context: EncodeContext,
    ) {
        buffer.writeShort(value.utf8Size().toShort())
        buffer.writeText(value)
    }

    override fun decode(
        buffer: ReadBuffer,
        context: DecodeContext,
    ): String {
        val length = buffer.readShort().toInt() and 0xFFFF
        return buffer.readText(length)
    }

    override fun frameSize(
        stream: StreamProcessor,
        baseOffset: Int,
    ): FrameSize {
        if (stream.available() - baseOffset < 2) return FrameSize.NeedsMoreData
        val length = ((stream.peekByte(baseOffset).toInt() and 0xFF) shl 8) or (stream.peekByte(baseOffset + 1).toInt() and 0xFF)
        return FrameSize.declared(2, length.toLong())
    }
}
