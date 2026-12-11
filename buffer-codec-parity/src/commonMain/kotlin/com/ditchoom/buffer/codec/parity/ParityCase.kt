package com.ditchoom.buffer.codec.parity

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.wire.FixedHeader
import com.ditchoom.buffer.codec.wire.FramePeek
import kotlin.random.Random

/**
 * One `@ProtocolMessage` schema through both generated shapes: [owned], its owned codec, and the
 * lent head codec the harness bridged from the same IR (framed as type 1 of its own root, so the lent
 * body is exactly the owned bytes).
 */
interface ParityCase<T : Any> {
    val name: String
    val owned: Codec<T>

    /** A valid value, built from [r]. May throw when the type's own checks refuse the draw. */
    fun random(r: Random): T

    fun lentWireSize(value: T): Int

    fun lentEncode(
        out: WriteBuffer,
        value: T,
    )

    fun lentPeek(
        input: ReadBuffer,
        maxPacketBytes: ByteCount,
    ): FramePeek

    /** The value the lent head reads, rebuilt into the owned type. */
    fun lentDecode(
        input: ReadBuffer,
        frame: FixedHeader,
    ): T
}

private const val TEXT = "abcxyz09 /-_ÄéßΩж中文😀"

/** Text drawn from ASCII, two-, three- and four-byte UTF-8. */
internal fun randomText(r: Random): String {
    val n = r.nextInt(0, 12)
    val sb = StringBuilder()
    repeat(n) {
        val k = r.nextInt(TEXT.length - 1)
        val c = TEXT[k]
        when {
            c.isHighSurrogate() -> sb.append(c).append(TEXT[k + 1])
            !c.isLowSurrogate() -> sb.append(c)
        }
    }
    return sb.toString()
}
