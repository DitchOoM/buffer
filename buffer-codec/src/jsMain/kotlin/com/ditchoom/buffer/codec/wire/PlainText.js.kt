package com.ditchoom.buffer.codec.wire

internal actual fun plainText(
    text: String,
    forbids: Long,
): Boolean = plainTextByIndex(text, forbids)
