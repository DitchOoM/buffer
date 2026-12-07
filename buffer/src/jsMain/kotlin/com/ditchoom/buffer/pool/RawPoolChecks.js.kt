package com.ditchoom.buffer.pool

// Single-threaded runtimes with no debug-build signal: the raw path stays the plain take and give-back.
internal actual val rawPoolChecks: Boolean = false
