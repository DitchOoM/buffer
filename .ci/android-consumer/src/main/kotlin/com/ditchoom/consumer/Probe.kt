package com.ditchoom.consumer

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.crypto.sha256
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.toReadBuffer

/**
 * What an app calls from the modules the consumer depends on: a buffer, its text and a digest of it (the other modules are on the class path, so their AAR metadata and consumer rules are part of the build). Never run: compiled at the lowest
 * compileSdk the published AARs allow, shrunk by R8 and linted, so a public signature that needs a newer SDK, or a consumer rule that
 * does not keep what a module needs, fails here and not in an app.
 */
fun probe(text: String): String {
    val input = text.toReadBuffer()
    val out = BufferFactory.Default.allocate(32.bytes)
    sha256(input, out)
    out.resetForRead()
    return out.readText(out.remaining())
}
