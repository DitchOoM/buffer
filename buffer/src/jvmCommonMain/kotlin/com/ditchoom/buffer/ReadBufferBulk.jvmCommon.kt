package com.ditchoom.buffer

internal actual fun ReadBuffer.contentEqualsPlatform(other: ReadBuffer): Boolean = contentEqualsCommon(other)

internal actual fun ReadBuffer.mismatchPlatform(other: ReadBuffer): Int = mismatchCommon(other)

internal actual fun ReadBuffer.indexOfBytePlatform(byte: Byte): Int = indexOfByteCommon(byte)

internal actual fun ReadBuffer.regionEqualsPlatform(
    thisOffset: Int,
    other: ReadBuffer,
    otherOffset: Int,
    length: Int,
): Boolean = regionEqualsCommon(thisOffset, other, otherOffset, length)

internal actual fun WriteBuffer.fillPlatform(value: Byte): WriteBuffer = fillCommon(value)

internal actual fun ReadWriteBuffer.xorMaskPlatform(
    mask: Int,
    maskOffset: Int,
) = xorMaskCommon(mask, maskOffset)
