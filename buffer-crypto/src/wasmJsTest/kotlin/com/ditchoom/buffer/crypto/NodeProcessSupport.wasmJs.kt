@file:OptIn(ExperimentalWasmJsInterop::class)

package com.ditchoom.buffer.crypto

import kotlin.js.ExperimentalWasmJsInterop

internal actual fun <R> withoutNodeProcess(block: () -> R): R {
    val saved = hideProcess()
    try {
        return block()
    } finally {
        restoreProcess(saved)
    }
}

@JsFun(
    """
    () => {
        const saved = Object.getOwnPropertyDescriptor(globalThis, 'process');
        Object.defineProperty(globalThis, 'process', { value: undefined, configurable: true, writable: true });
        return saved;
    }
    """,
)
private external fun hideProcess(): JsAny

@JsFun("(saved) => { Object.defineProperty(globalThis, 'process', saved); }")
private external fun restoreProcess(saved: JsAny)
