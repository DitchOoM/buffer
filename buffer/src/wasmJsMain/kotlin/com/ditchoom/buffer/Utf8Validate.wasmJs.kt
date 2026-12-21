@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

internal actual fun ReadBuffer.validateUtf8Platform(
    offset: Int,
    length: Int,
    from: Utf8Progress.Valid,
): Utf8Progress = validateUtf8Common(offset, length, from)

internal actual fun ReadBuffer.decodeCheckedUtf8Platform(
    start: Int,
    length: Int,
): String? = decodeCheckedUtf8Managed(start, length)
