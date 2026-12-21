@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.ditchoom.buffer

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer

// One validating simdutf pass: the proof already holds, so a refusal only means the bytes changed after it.
internal actual fun decodeProvenUtf8(
    pointer: CPointer<ByteVar>,
    length: Int,
): String? =
    try {
        decodeUtf8OnePass(pointer, length)
    } catch (
        @Suppress("SwallowedException") e: CharacterCodingException,
    ) {
        null
    }
