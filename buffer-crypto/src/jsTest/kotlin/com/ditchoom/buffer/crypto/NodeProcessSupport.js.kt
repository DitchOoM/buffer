package com.ditchoom.buffer.crypto

internal actual fun <R> withoutNodeProcess(block: () -> R): R {
    val saved = hideProcess()
    try {
        return block()
    } finally {
        restoreProcess(saved)
    }
}

private fun hideProcess(): dynamic =
    js(
        """
        (function () {
            var saved = Object.getOwnPropertyDescriptor(globalThis, 'process');
            Object.defineProperty(globalThis, 'process', { value: undefined, configurable: true, writable: true });
            return saved;
        })()
        """,
    )

@Suppress("UnusedParameter") // referenced inside the js(...) template
private fun restoreProcess(saved: dynamic) {
    js("Object.defineProperty(globalThis, 'process', saved)")
}
