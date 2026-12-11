package com.ditchoom.buffer.codec.test.protocols.slice11a

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.Codec
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.EncodeException
import com.ditchoom.buffer.codec.WireSize
import kotlin.Int

public object ProbeConditionalCodec : Codec<ProbeConditional> {
  override val wireSize: WireSize =
      WireSize.exact(1.bytes) + (ProbeSealedDelegateCodec.wireSize).or(WireSize.exact(0.bytes))

  override fun wireSize(`value`: ProbeConditional, context: EncodeContext): WireSize = WireSize.exact(1.bytes) + value.seal.let { __present -> if (__present == null) WireSize.exact(0.bytes) else ProbeSealedDelegateCodec.wireSize(__present, context) }

  override fun decode(buffer: ReadBuffer, context: DecodeContext): ProbeConditional {
    val present = buffer.readByte() != 0.toByte()
    val seal: ProbeSealed? = if (present) ProbeSealedDelegateCodec.decode(buffer, context) else null
    return ProbeConditional(present = present, seal = seal)
  }

  override fun encode(
    buffer: WriteBuffer,
    `value`: ProbeConditional,
    context: EncodeContext,
  ) {
    buffer.writeByte(if (value.present) 1.toByte() else 0.toByte())
    if (value.present) {
      val sealValue = value.seal ?: throw EncodeException(fieldPath = "ProbeConditional.seal", reason = "@When(\"present\") predicate is true but field is null")
      ProbeSealedDelegateCodec.encode(buffer, sealValue, context)
    }
  }

  override fun sizeHint(`value`: ProbeConditional, context: EncodeContext): Int = 1
}
