package com.ditchoom.buffer.codec.test.protocols.batch

import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int

public object SignedAndUnsignedMixCodec : Codec<SignedAndUnsignedMix>, FrameDetector {
  override val wireSize: WireSize = WireSize.Unknown

  override fun decode(buffer: ReadBuffer, context: DecodeContext): SignedAndUnsignedMix {
    val __batch1 = buffer.readInt()
    val signed: kotlin.Byte
    val unsigned: kotlin.UByte
    val signedShort: kotlin.Short
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      signed = (__batch1 ushr 24 and 0xFF).toByte()
      unsigned = (__batch1 ushr 16 and 0xFF).toUByte()
      signedShort = (__batch1 and 0xFFFF).toShort()
    } else {
      signed = (__batch1 and 0xFF).toByte()
      unsigned = (__batch1 ushr 8 and 0xFF).toUByte()
      signedShort = (__batch1 ushr 16 and 0xFFFF).toShort()
    }
    return SignedAndUnsignedMix(signed = signed, unsigned = unsigned, signedShort = signedShort)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: SignedAndUnsignedMix,
    context: EncodeContext,
  ) {
    if (buffer.byteOrder == ByteOrder.BIG_ENDIAN) {
      buffer.writeInt(((value.signed.toInt() and 0xFF) shl 24) or ((value.unsigned.toInt() and 0xFF) shl 16) or (value.signedShort.toInt() and 0xFFFF))
    } else {
      buffer.writeInt((value.signed.toInt() and 0xFF) or ((value.unsigned.toInt() and 0xFF) shl 8) or ((value.signedShort.toInt() and 0xFFFF) shl 16))
    }
  }

  override fun wireSize(`value`: SignedAndUnsignedMix, context: EncodeContext): WireSize = WireSize.exact(4)

  override fun sizeHint(`value`: SignedAndUnsignedMix, context: EncodeContext): Int = 4

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = FrameSize.declared(0, 4L)
}
