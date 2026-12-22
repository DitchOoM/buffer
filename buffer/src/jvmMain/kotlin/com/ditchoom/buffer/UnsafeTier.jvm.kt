package com.ditchoom.buffer

import java.nio.ByteBuffer

internal actual val invokeCleanerFn: ((ByteBuffer) -> Unit)? =
    TheUnsafe.instance?.let { unsafe -> { buffer: ByteBuffer -> unsafe.invokeCleaner(buffer) } }

internal actual val unsafeArrayCopyAvailable: Boolean = true
