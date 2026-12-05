package com.ditchoom.buffer

internal actual fun scanUtf8(text: CharSequence): Utf8Scan = scanUtf8Chars(text.length, 0) { text[it] }
