@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class, kotlinx.cinterop.UnsafeNumber::class)

package com.ditchoom.buffer

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.convert
import kotlinx.cinterop.toCPointer
import platform.posix.memmove

internal actual fun moveNativeMemory(
    srcAddress: Long,
    dstAddress: Long,
    size: Int,
): Boolean {
    memmove(dstAddress.toCPointer<ByteVar>(), srcAddress.toCPointer<ByteVar>(), size.convert())
    return true
}
