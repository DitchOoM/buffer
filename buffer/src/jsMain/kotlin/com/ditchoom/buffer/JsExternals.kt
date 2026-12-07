package com.ditchoom.buffer

import org.khronos.webgl.Int8Array

/** The JS `SharedArrayBuffer`, declared here so the library depends on the Kotlin/JS stdlib alone. */
external class SharedArrayBuffer(
    length: Int,
)

internal external interface JsTextDecoderOptions

@JsName("TextDecoder")
internal external class JsTextDecoder(
    label: String,
    options: JsTextDecoderOptions,
) {
    fun decode(input: Int8Array): String
}

@JsName("TextEncoder")
internal external class JsTextEncoder
