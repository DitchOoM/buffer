package com.ditchoom.buffer.text

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.readString

private const val CR: Byte = '\r'.code.toByte()
private const val LF: Byte = '\n'.code.toByte()

/**
 * Reads a line of text from the buffer, handling all common line endings:
 * - `\n` (Unix/Linux/macOS)
 * - `\r\n` (Windows)
 * - `\r` (Classic Mac)
 *
 * The line ending characters are consumed but not included in the result.
 * The line is decoded as UTF-8.
 *
 * This implementation uses bulk search operations (indexOf) for better performance
 * on long lines compared to byte-by-byte scanning.
 */
fun ReadBuffer.readLine(): CharSequence {
    if (remaining() == 0) return ""

    val startPos = position()

    // Use bulk search to find line endings (much faster than byte-by-byte)
    val crIndex = indexOf(CR) // Relative to current position
    val lfIndex = indexOf(LF) // Relative to current position

    // Determine content length and line ending size
    val (contentLength, lineEndingSize) =
        when {
            crIndex == -1 && lfIndex == -1 -> {
                // No line ending - read to end of buffer
                remaining() to 0
            }
            crIndex == -1 -> {
                // Only \n found
                lfIndex to 1
            }
            lfIndex == -1 -> {
                // Only \r found
                crIndex to 1
            }
            lfIndex < crIndex -> {
                // \n comes first
                lfIndex to 1
            }
            else -> {
                // \r comes first (crIndex <= lfIndex)
                // Check if followed immediately by \n (CRLF)
                if (lfIndex == crIndex + 1) {
                    crIndex to 2 // \r\n
                } else {
                    crIndex to 1 // Just \r
                }
            }
        }

    val result = readString(contentLength)
    position(startPos + contentLength + lineEndingSize)
    return result
}
