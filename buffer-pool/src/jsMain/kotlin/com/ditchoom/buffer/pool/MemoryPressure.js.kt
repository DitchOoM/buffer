package com.ditchoom.buffer.pool

// No standard memory-pressure signal here (Android is wired by its startup initializer): the idle cap is the bound,
// and a server may call BufferPool.io.trim() after a spike. No timer threads in a library.
internal actual fun startMemoryPressureTrimming() = Unit
