@file:OptIn(MqttCodecInternals::class)

package com.ditchoom.buffer.codec.test.lent.mqtt

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import kotlin.jvm.JvmInline

/**
 * A packet's fixed header (§2.1): the first byte and the remaining length. One `Long`.
 * [totalBytes] is the whole packet: this header plus the [remainingLength] bytes after it.
 */
@JvmInline
value class FixedHeader internal constructor(
    // bits 0-7 first byte, 8-35 remaining length
    internal val bits: Long,
) {
    val type: PacketType get() = PacketType.ofNibble(firstByte ushr 4)

    /** The low nibble of the first byte. */
    val flags: Int get() = firstByte and 0x0F

    val firstByte: Int get() = (bits and 0xFF).toInt()

    val remainingLength: Int get() = (bits ushr 8).toInt()

    /** One byte of type and flags plus the 1 to 4 bytes of the remaining length. */
    val headerBytes: Int get() = 1 + VariableByteInteger.size(remainingLength)

    val totalBytes: Int get() = headerBytes + remainingLength

    override fun toString(): String = "FixedHeader($type, flags=$flags, remaining=$remainingLength)"

    internal companion object {
        fun of(
            firstByte: Int,
            remainingLength: Int,
        ): FixedHeader = FixedHeader(firstByte.toLong() or (remainingLength.toLong() shl 8))
    }
}

/**
 * The answer of [MqttFrames.peek]: a [FixedHeader] ready to decode, or how many bytes, counted
 * from the packet's first byte, must be offered before asking again. One `Long`.
 */
@JvmInline
value class FramePeek private constructor(
    // >= 0: a FixedHeader's bits; < 0: minus the byte count needed
    @PublishedApi internal val bits: Long,
) {
    inline fun <R> fold(
        ready: (FixedHeader) -> R,
        needAtLeast: (bytes: Int) -> R,
    ): R = if (bits >= 0) ready(header()) else needAtLeast((-bits).toInt())

    @PublishedApi internal fun header(): FixedHeader = FixedHeader(bits)

    override fun toString(): String = fold({ "FramePeek.Ready($it)" }, { "FramePeek.NeedAtLeast($it)" })

    internal companion object {
        fun ready(header: FixedHeader): FramePeek = FramePeek(header.bits)

        fun needAtLeast(bytes: Int): FramePeek = FramePeek(-bytes.toLong())
    }
}

/**
 * Bytes left over when the stream ended inside a packet. Counts only: the partial bytes are
 * never kept.
 */
sealed interface Truncation {
    val receivedBytes: Int

    /** The stream ended before the fixed header was complete. */
    class InFixedHeader(
        override val receivedBytes: Int,
    ) : Truncation {
        override fun toString(): String = "Truncation.InFixedHeader(received=$receivedBytes)"
    }

    /** The stream ended inside a [type] packet of [expectedBytes] after [receivedBytes]. */
    class InPacket(
        val type: PacketType,
        val expectedBytes: Int,
        override val receivedBytes: Int,
    ) : Truncation {
        override fun toString(): String = "Truncation.InPacket($type, expected=$expectedBytes, received=$receivedBytes)"
    }
}

/**
 * Packet boundaries on a byte stream. Every function reads from the buffer's position without
 * moving it, so the bytes can be offered again with more behind them (reassembly at any split).
 */
object MqttFrames {
    /** The shortest packet: a first byte and a zero remaining length. */
    const val MIN_PACKET_BYTES: Int = 2

    /** The largest remaining length a fixed header can carry (§2.2.3). */
    const val MAX_REMAINING_LENGTH: Int = 268_435_455

    /**
     * The next packet if all of it is in [input], else how many bytes it needs. Refuses a packet
     * larger than [maxPacketBytes] from its fixed header, before its body arrives.
     *
     * @throws MqttDecodeException for a reserved type, wrong flags, a bad remaining length, or
     *   [DecodeFailure.TooLarge].
     */
    fun peek(
        input: ReadBuffer,
        version: ProtocolVersion,
        maxPacketBytes: Int,
    ): FramePeek {
        val header = peekHeader(input, version, maxPacketBytes)
        return header.fold(
            ready = { if (it.totalBytes <= input.remaining()) header else FramePeek.needAtLeast(it.totalBytes) },
            needAtLeast = { header },
        )
    }

    /**
     * The next packet's fixed header once its 2 to 5 bytes are in [input], whether or not its body
     * is. For a PUBLISH whose payload is read in pieces; everything else uses [peek].
     */
    fun peekHeader(
        input: ReadBuffer,
        version: ProtocolVersion,
        maxPacketBytes: Int,
    ): FramePeek {
        val start = input.position()
        val available = input.remaining()
        if (available < MIN_PACKET_BYTES) return FramePeek.needAtLeast(MIN_PACKET_BYTES)
        val first = input[start].toInt() and 0xFF
        val type = typeOf(first, version)
        checkFlags(type, first and 0x0F)
        val read = VariableByteInteger.read(input, start + 1, start + available, WireField.RemainingLength)
        if (read < 0) return FramePeek.needAtLeast(1 + (-read).toInt())
        val remaining = VariableByteInteger.valueOf(read)
        val header = FixedHeader.of(first, remaining)
        if (header.totalBytes > maxPacketBytes) {
            throw MqttDecodeException(DecodeFailure.TooLarge(type, header.totalBytes.toLong(), maxPacketBytes))
        }
        return FramePeek.ready(header)
    }

    /** What the stream held of an unfinished packet when it ended. [input] holds the leftover bytes. */
    fun truncation(
        input: ReadBuffer,
        version: ProtocolVersion,
    ): Truncation {
        val received = input.remaining()
        val peek =
            try {
                peekHeader(input, version, Int.MAX_VALUE)
            } catch (malformed: MqttDecodeException) {
                return Truncation.InFixedHeader(received)
            }
        return peek.fold(
            ready = { Truncation.InPacket(it.type, it.totalBytes, received) },
            needAtLeast = { Truncation.InFixedHeader(received) },
        )
    }

    /** Writes a fixed header. [remainingLength] must be at most [MAX_REMAINING_LENGTH]. */
    @MqttCodecInternals
    fun writeHeader(
        out: WriteBuffer,
        firstByte: Int,
        remainingLength: Int,
    ) {
        out.writeByte(firstByte.toByte())
        VariableByteInteger.write(out, remainingLength)
    }

    /** The whole packet size for [remainingLength], refusing one the header cannot carry. */
    @MqttCodecInternals
    fun totalBytes(
        type: PacketType,
        remainingLength: Long,
    ): Int {
        if (remainingLength > MAX_REMAINING_LENGTH) throw MqttEncodeException(EncodeRefusal.PacketTooLarge(type, remainingLength))
        val r = remainingLength.toInt()
        return 1 + VariableByteInteger.size(r) + r
    }

    /** Throws [EncodeRefusal.NoRoom] unless [out] has room for [needed] bytes. Checked before writing anything. */
    @MqttCodecInternals
    fun requireRoom(
        out: WriteBuffer,
        needed: Int,
    ) {
        val room = out.limit() - out.position()
        if (room < needed) throw MqttEncodeException(EncodeRefusal.NoRoom(needed, room))
    }

    private fun typeOf(
        first: Int,
        version: ProtocolVersion,
    ): PacketType {
        val nibble = first ushr 4
        if (nibble == 0 || (nibble == 15 && version == ProtocolVersion.V311)) {
            throw MqttDecodeException(DecodeFailure.ReservedPacketType(nibble))
        }
        return PacketType.ofNibble(nibble)
    }

    private fun checkFlags(
        type: PacketType,
        flags: Int,
    ) {
        val ok =
            if (type == PacketType.Publish) {
                val qos = (flags ushr 1) and 0b11
                qos != 3 && !(qos == 0 && flags and 0b1000 != 0)
            } else {
                flags == type.fixedFlags
            }
        if (!ok) throw MqttDecodeException(DecodeFailure.InvalidFlags(type, flags))
    }
}

/** The variable byte integer of §1.5.5: 7 bits per byte, low group first, at most four bytes. */
object VariableByteInteger {
    const val MAX_VALUE: Int = 268_435_455

    /** Encoded size of [value], 1 to 4. */
    fun size(value: Int): Int =
        when {
            value < 128 -> 1
            value < 16_384 -> 2
            value < 2_097_152 -> 3
            else -> 4
        }

    /** Writes [value] (0 to [MAX_VALUE]) in its shortest form. */
    fun write(
        out: WriteBuffer,
        value: Int,
    ) {
        var v = value
        do {
            var b = v and 0x7F
            v = v ushr 7
            if (v > 0) b = b or 0x80
            out.writeByte(b.toByte())
        } while (v > 0)
    }

    /**
     * Reads the integer at absolute [index] of [input] without moving its position, reading no
     * byte at or past [end]. Answers the value and its byte count packed (see [valueOf] and
     * [lengthOf]), or minus the bytes needed past [index] when [end] cuts it short.
     *
     * @throws MqttDecodeException with [DecodeFailure.InvalidVariableByteInteger] for a fifth
     *   byte or a form longer than needed.
     */
    fun read(
        input: ReadBuffer,
        index: Int,
        end: Int,
        field: WireField,
    ): Long {
        var value = 0
        var shift = 0
        var i = index
        while (true) {
            if (i >= end) return -(i - index + 1).toLong()
            val b = input[i].toInt() and 0xFF
            value = value or ((b and 0x7F) shl shift)
            i++
            if (b and 0x80 == 0) {
                val length = i - index
                if (length > 1 && b == 0) throw MqttDecodeException(DecodeFailure.InvalidVariableByteInteger(field))
                return value.toLong() or (length.toLong() shl 32)
            }
            shift += 7
            if (shift == 28) throw MqttDecodeException(DecodeFailure.InvalidVariableByteInteger(field))
        }
    }

    /** The value of a successful [read]. */
    fun valueOf(read: Long): Int = (read and 0xFFFF_FFFFL).toInt()

    /** The byte count of a successful [read]. */
    fun lengthOf(read: Long): Int = (read ushr 32).toInt()
}
