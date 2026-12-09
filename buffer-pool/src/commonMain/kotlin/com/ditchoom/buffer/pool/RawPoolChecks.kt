package com.ditchoom.buffer.pool

/**
 * Whether [BufferPool.releaseRaw] runs its misuse checks: JVM with assertions on (`-ea`, every Gradle
 * test task), Kotlin/Native debug binaries. Off in release builds and on JS/Wasm.
 */
internal expect val rawPoolChecks: Boolean
