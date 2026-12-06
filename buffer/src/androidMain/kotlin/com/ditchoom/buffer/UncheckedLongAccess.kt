package com.ditchoom.buffer

import java.nio.ByteBuffer

// Android keeps the ByteBuffer path: no base address, so the unchecked accessors are never reached.
internal actual fun uncheckedBaseAddress(buffer: ByteBuffer): Long = 0L

internal actual fun uncheckedGetLong(address: Long): Long = throw UnsupportedOperationException("No unchecked access on Android")

internal actual fun uncheckedPutLong(
    address: Long,
    value: Long,
): Unit = throw UnsupportedOperationException("No unchecked access on Android")
