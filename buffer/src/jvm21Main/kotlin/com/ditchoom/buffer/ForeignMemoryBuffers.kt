package com.ditchoom.buffer

internal fun isForeignMemoryBuffer(buffer: WriteBuffer): Boolean =
    buffer is FfmBuffer || buffer is FfmAutoBuffer || buffer is FfmSliceBuffer
