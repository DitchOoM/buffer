package com.ditchoom.buffer.codec.test.protocols.slice10e

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.codec.textPolicy
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.swapBytes
import com.ditchoom.buffer.writeText
import com.ditchoom.buffer.writeUByte
import kotlin.Int
import kotlin.String

public object RemoteCommandCodec : Codec<RemoteCommand> {
  override val wireSize: WireSize =
      WireSize.exact(2.bytes) + WireSize.atMost(65_535.bytes) + RemoteCommandPayloadCodec.wireSize

  override fun wireSize(`value`: RemoteCommand, context: EncodeContext): WireSize = WireSize.exact(2.bytes) + WireSize.text(value.id.length, Utf8.Strict) + RemoteCommandPayloadCodec.wireSize(value.payload, context)

  override fun decode(buffer: ReadBuffer, context: DecodeContext): RemoteCommand {
    val idPrefixRaw = buffer.readShort()
    val idPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefixRaw else swapBytes(idPrefixRaw)).toUShort().toUInt()
    val idLength = idPrefix.toInt()
    val id = buffer.readText(idLength, context.textPolicy())
    val payload = RemoteCommandPayloadCodec.decode(buffer, context)
    return RemoteCommand(id = id, payload = payload)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: RemoteCommand,
    context: EncodeContext,
  ) {
    val idSizePosition = buffer.position()
    repeat(2) { buffer.writeUByte(0u) }
    val idBodyStart = buffer.position()
    buffer.writeText(value.id, context.textPolicy())
    val idEndPosition = buffer.position()
    val idByteCount = idEndPosition - idBodyStart
    if (idByteCount > 65_535) {
      throw EncodeException(fieldPath = "RemoteCommand.id", reason = """UTF-8 byte length ${idByteCount} exceeds @LengthPrefixed(LengthPrefix.Short) max 65535""")
    }
    buffer.position(idSizePosition)
    val idPrefix = idByteCount.toUInt()
    buffer.writeShort(if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefix.toShort() else swapBytes(idPrefix.toShort()))
    buffer.position(idEndPosition)
    RemoteCommandPayloadCodec.encode(buffer, value.payload, context)
  }

  override fun sizeHint(`value`: RemoteCommand, context: EncodeContext): Int = 2 + value.id.length

  public fun partial(buffer: ReadBuffer, context: DecodeContext): Partial {
    val idPrefixRaw = buffer.readShort()
    val idPrefix = (if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) idPrefixRaw else swapBytes(idPrefixRaw)).toUShort().toUInt()
    val idLength = idPrefix.toInt()
    val id = buffer.readText(idLength, context.textPolicy())
    return Partial(id = id, buffer = buffer, context = context)
  }

  public class Partial internal constructor(
    public val id: String,
    private val buffer: ReadBuffer,
    private val context: DecodeContext,
  ) {
    public fun complete(): RemoteCommand {
      val payload = RemoteCommandPayloadCodec.decode(buffer, context)
      return RemoteCommand(id = id, payload = payload)
    }
  }
}
