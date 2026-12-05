package com.ditchoom.buffer.codec.test.protocols.valueclassstring

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DEFAULT_TEXT_POLICY
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.PeekResult
import com.ditchoom.buffer.codec.TextPolicyKey
import com.ditchoom.buffer.codec.WireSize
import com.ditchoom.buffer.stream.StreamProcessor
import kotlin.Int

public object RemainingValueClassIdCodec : Codec<RemainingValueClassId> {
  override fun decode(buffer: ReadBuffer, context: DecodeContext): RemainingValueClassId {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    val kind = buffer.readByte()
    val id = SessionId(buffer.readText(buffer.remaining(), __textPolicy))
    return RemainingValueClassId(kind = kind, id = id)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: RemainingValueClassId,
    context: EncodeContext,
  ) {
    val __textPolicy = context[TextPolicyKey] ?: DEFAULT_TEXT_POLICY
    buffer.writeByte(value.kind)
    buffer.writeText(value.id.value, __textPolicy)
  }

  override fun wireSize(`value`: RemainingValueClassId, context: EncodeContext): WireSize = WireSize.Unknown

  override fun sizeHint(`value`: RemainingValueClassId, context: EncodeContext): Int = 1 + value.id.value.length

  override fun peekFrameSize(stream: StreamProcessor, baseOffset: Int): PeekResult = PeekResult.NoFraming
}
