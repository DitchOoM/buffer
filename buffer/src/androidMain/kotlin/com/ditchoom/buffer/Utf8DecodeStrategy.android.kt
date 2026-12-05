package com.ditchoom.buffer

// ART: the array loop wins below 512 bytes, where ICU's ~0.8 µs JNI setup dominates; from 512 up
// ICU is faster on ASCII-heavy text (Pixel 10a, API 37: ASCII with one late é, 768 B: loop 1.09x
// the old readText, ICU 0.85x).
internal actual val utf8DecodeStrategy: Utf8DecodeStrategy = Utf8DecodeStrategy.PlatformDecoderFrom(minBytes = 512)
