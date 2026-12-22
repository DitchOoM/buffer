package com.ditchoom.buffer.crypto

/**
 * Runs [block] while `globalThis.process` is hidden, so the engine looks like a browser (no
 * `process.versions.node`), then puts it back. [block] must be synchronous: the test runner itself needs
 * `process` between tests.
 */
internal expect fun <R> withoutNodeProcess(block: () -> R): R
