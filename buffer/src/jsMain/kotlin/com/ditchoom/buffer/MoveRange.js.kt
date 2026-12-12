package com.ditchoom.buffer

internal actual fun moveNativeMemory(
    srcAddress: Long,
    dstAddress: Long,
    size: Int,
): Boolean = false
