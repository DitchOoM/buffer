package com.ditchoom.buffer

import java.nio.ByteBuffer

internal actual fun moveByteBufferRange(
    buffer: ByteBuffer,
    from: Int,
    to: Int,
    length: Int,
) = moveByteBufferRangeByLongs(buffer, from, to, length)
