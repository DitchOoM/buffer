package bench.encode

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferOverflowException
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.Encoder
import com.ditchoom.buffer.writeText

/** An encoder that reports no size and writes [text] as UTF-8: what a serializer-backed codec looks like to the sizing policy. */
class TextEncoder(
    private val text: String,
) : Encoder<Unit> {
    var encodes = 0

    override fun encode(
        buffer: WriteBuffer,
        value: Unit,
        context: EncodeContext,
    ) {
        encodes++
        buffer.writeText(text)
    }
}

/** `encodeToPlatformBuffer` for an unknown size as it was: start at the encoder's size hint, double and re-encode on overflow. */
fun Encoder<Unit>.encodeGrowingAndRetrying(factory: BufferFactory = BufferFactory.Default): PlatformBuffer {
    var capacity = maxOf(sizeHint(Unit, EncodeContext.Empty), 1)
    while (true) {
        val buffer = factory.allocate(capacity.bytes)
        try {
            encode(buffer, Unit, EncodeContext.Empty)
            buffer.resetForRead()
            return buffer
        } catch (overflow: BufferOverflowException) {
            buffer.freeNativeMemory()
            capacity *= 2
        }
    }
}

fun asciiText(bytes: Int): String = buildString(bytes) { for (i in 0 until bytes) append('a' + i % 26) }

/** A factory that adds up the capacity it hands out: the native memory an encode asks for. */
class CountingFactory : BufferFactory by BufferFactory.Default {
    var allocatedBytes = 0L

    override fun allocate(
        size: com.ditchoom.buffer.ByteCount,
        byteOrder: com.ditchoom.buffer.ByteOrder,
    ): PlatformBuffer {
        allocatedBytes += size.inWholeBytes
        return BufferFactory.Default.allocate(size, byteOrder)
    }
}
