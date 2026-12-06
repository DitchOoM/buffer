package com.ditchoom.buffer.codec.wire

// By index, not through a copied CharArray window: on JDK 25 (x86-64, alien bench lane) the window
// cost a lent PUBLISH encode 10 ns at 16 B and 22 ns at 1 KiB, in a fresh JVM and after a UTF-16
// string had polluted String.charAt's profile alike.
internal actual fun plainText(
    text: String,
    forbids: Long,
): Boolean = plainTextByIndex(text, forbids)
