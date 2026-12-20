package com.ditchoom.buffer

// A JsBuffer is one array copy through ManagedMemoryAccess, handled before this; nothing else here has a bulk range copy.
internal actual fun ReadBuffer.getRangePlatform(
    index: Int,
    dst: ByteArray,
    offset: Int,
    length: Int,
): Boolean = false

internal actual fun ReadBuffer.decodeUtf8RangePlatform(
    index: Int,
    length: Int,
): String? = null
