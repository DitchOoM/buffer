package com.ditchoom.buffer.pool

private object RawPoolChecksAnchor

internal actual val rawPoolChecks: Boolean = RawPoolChecksAnchor::class.java.desiredAssertionStatus()
