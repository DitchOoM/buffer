package com.ditchoom.buffer

// HotSpot: the array loop beat the JDK's own CharsetDecoder at every measured size and script.
internal actual val utf8DecodeStrategy: Utf8DecodeStrategy = Utf8DecodeStrategy.ArrayLoop
