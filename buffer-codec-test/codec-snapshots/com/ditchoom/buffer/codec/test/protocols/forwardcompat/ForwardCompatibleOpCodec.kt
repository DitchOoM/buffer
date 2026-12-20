package com.ditchoom.buffer.codec.test.protocols.forwardcompat

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.ForwardCompatibleFactoryKey
import com.ditchoom.buffer.codec.FrameDetector
import com.ditchoom.buffer.codec.FrameSize
import com.ditchoom.buffer.codec.FramedBodyTruncatedException
import com.ditchoom.buffer.codec.FramedEncoder
import com.ditchoom.buffer.codec.declaredFrameBytes
import com.ditchoom.buffer.codec.test.protocols.mqtt.MqttRemainingLengthCodec
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readUByte
import com.ditchoom.buffer.stream.StreamProcessor
import com.ditchoom.buffer.writeUByte
import java.lang.IndexOutOfBoundsException
import kotlin.Boolean
import kotlin.Int

public object ForwardCompatibleOpCodec : FrameDetector {
  /**
   * How many dispatch values this dispatcher routes (one per variant).
   */
  public val dispatchValueCount: Int
    get() = 2

  /**
   * The dispatch value of the variant at [index], in declaration order.
   */
  public fun dispatchValueAt(index: Int): Int = when (index) {
    0 -> 18
    1 -> 52
    else -> throw IndexOutOfBoundsException("dispatchValueAt index: " + index)
  }

  /**
   * True when [value] is the dispatch value of one of this dispatcher's variants.
   */
  public fun isDispatchValue(`value`: Int): Boolean = when (value) {
    18, 52 -> true
    else -> false
  }

  /**
   * The dispatch value a datagram or frame starting with [firstByte] (0..255) would route by.
   * Builds the discriminator from that one byte; the result may match no variant,
   * so pair it with [isDispatchValue].
   */
  public fun dispatchValueOf(firstByte: Int): Int = OpCode((firstByte and 0xFF).toUByte()).code

  public fun decode(buffer: ReadBuffer, context: DecodeContext): ForwardCompatibleOp {
    val discriminatorPosition = buffer.position()
    val __discriminator = OpCodeCodec.decode(buffer, context)
    val __dispatchValue = __discriminator.code
    return when (__dispatchValue) {
      18 -> ForwardCompatibleOpScrollCodec.decodeAfterHeader(buffer, __discriminator, context)
      52 -> ForwardCompatibleOpSetTitleCodec.decodeAfterHeader(buffer, __discriminator, context)
      else -> {
        buffer.position(discriminatorPosition)
        val __fcOpcode = buffer.readUByte().toInt()
        val __fcLength = MqttRemainingLengthCodec.decode(buffer, context)
        if (declaredFrameBytes((0).bytes, __fcLength.toLong()) > buffer.remaining()) {
          throw FramedBodyTruncatedException("Unknown.@ForwardCompatible", buffer.position(), (__fcLength.toLong()).bytes, (buffer.remaining()).bytes)
        }
        val __fcFrameEnd = buffer.position() + __fcLength.toInt()
        val __fcFactory = context[ForwardCompatibleFactoryKey] ?: BufferFactory.managed()
        val __fcRaw = __fcFactory.allocate(__fcLength.toLong().bytes)
        val __fcSavedLimit = buffer.limit()
        buffer.setLimit(__fcFrameEnd)
        __fcRaw.write(buffer)
        buffer.setLimit(__fcSavedLimit)
        __fcRaw.resetForRead()
        ForwardCompatibleOp.Unknown(opcode = __fcOpcode, raw = __fcRaw)
      }
    }
  }

  public fun encode(
    `value`: ForwardCompatibleOp,
    context: EncodeContext,
    factory: BufferFactory,
  ): ReadBuffer = when (value) {
    is ForwardCompatibleOp.Scroll -> ForwardCompatibleOpScrollCodec.encode(value, context, factory)
    is ForwardCompatibleOp.SetTitle -> ForwardCompatibleOpSetTitleCodec.encode(value, context, factory)
    is ForwardCompatibleOp.Unknown -> FramedEncoder.encode(
      factory = factory,
      framingCodec = MqttRemainingLengthCodec,
      context = context,
      headerWireWidth = 1,
      writeHeader = { __fcBuf -> __fcBuf.writeUByte(value.opcode.toUByte()) },
    ) { __fcBuf ->
      __fcBuf.write(value.raw.slice())
    }
  }

  /**
   * Writes [value]'s frame at [buffer]'s position, in place, through its variant's `encodeInto`.
   */
  public fun encodeInto(
    buffer: WriteBuffer,
    `value`: ForwardCompatibleOp,
    context: EncodeContext,
  ) {
    when (value) {
      is ForwardCompatibleOp.Scroll -> ForwardCompatibleOpScrollCodec.encodeInto(buffer, value, context)
      is ForwardCompatibleOp.SetTitle -> ForwardCompatibleOpSetTitleCodec.encodeInto(buffer, value, context)
      is ForwardCompatibleOp.Unknown -> {
        buffer.writeUByte(value.opcode.toUByte())
        val __fcRaw = value.raw
        MqttRemainingLengthCodec.encode(buffer, __fcRaw.remaining().toUInt(), context)
        buffer.write(__fcRaw, __fcRaw.position(), __fcRaw.remaining())
      }
    }
  }

  override fun frameSize(stream: StreamProcessor, baseOffset: Int): FrameSize = MqttRemainingLengthCodec.peekLength(stream, baseOffset + 1).fold(declared = { __lengthWidth, __bodyBytes -> FrameSize.declared(1 + __lengthWidth, __bodyBytes) }, needsMoreData = { FrameSize.NeedsMoreData }, unframed = { FrameSize.Unframed })
}
