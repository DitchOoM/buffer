package com.ditchoom.buffer.pool

// ART does not intrinsify Unsafe.putByte(address): a byte per call made text into direct links
// 3-10x slower than into heap links on a Pixel 10a; staging text and copying in bulk matches heap.
internal actual val runtimeNativeLinkWrites: NativeLinkWrites = NativeLinkWrites.Staged
