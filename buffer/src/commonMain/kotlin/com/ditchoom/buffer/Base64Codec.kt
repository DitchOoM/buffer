package com.ditchoom.buffer

// Zero-copy (buffer-to-buffer, no intermediate ByteArray/String) Base64 encode/decode, RFC 4648.
//
// Like hex (see HexCodec.kt), encoding expands the data (3 bytes -> 4 ASCII chars) so it cannot be done
// in place; "zero-copy" means the bytes flow straight from one buffer into another with no String /
// ByteArray staging. The common code here is the portable fallback (check the source range once, then
// loop over the unchecked source accessor); native NativeMemoryAccess buffers override the members to
// run the whole transform in C (buf_base64_encode / buf_base64_decode), the same shape as hashRange/hex.
//
// Both the standard ('+' '/') and URL-safe ('-' '_') alphabets are supported. Decode is lenient: it
// accepts either alphabet and tolerates missing padding, so it round-trips any encoder variant. It rejects what RFC 4648
// s3.3 says MUST be rejected: a byte outside the alphabets, '=' anywhere but the end, padding that does not complete a
// quantum, and a data run no input encodes to (length 1 mod 4).

internal const val BASE64_STD_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
internal const val BASE64_URL_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
private const val BASE64_PAD = '='.code

// RFC 4648 alphabet offsets: 'a'..'z' follow the 26 upper-case letters, '0'..'9' follow the 52 letters.
private const val BASE64_LOWERCASE_OFFSET = 26
private const val BASE64_DIGIT_OFFSET = 52

/** Sextet value of '+'/'-' (index 62) and '/'/'_' (index 63) in the Base64 alphabet. */
private const val BASE64_PLUS_VALUE = 62
private const val BASE64_SLASH_VALUE = 63

/** Base64 groups 3 input bytes into 4 output characters. */
private const val BYTES_PER_GROUP = 3
private const val CHARS_PER_GROUP = 4

/** Bits per Base64 sextet (input/output unit widths). */
private const val SEXTET_BITS = 6
private const val OCTET_BITS = 8

/** Mask isolating one Base64 sextet (6 bits). */
private const val SEXTET_MASK = 0x3F

/** Low-2-bit mask carried from the first byte into the second sextet. */
private const val LOW_TWO_BITS = 0x03

/** Low-4-bit mask carried from the second byte into the third sextet. */
private const val LOW_FOUR_BITS = 0x0F

/** Shift amounts that align the carried bits within a Base64 group. */
private const val SHIFT_TWO = 2
private const val SHIFT_FOUR = 4

/** Output-length remainder of 2 input bytes within a group decodes to 1 extra byte; 3 → 2. */
private const val GROUP_TAIL_TWO = 2
private const val GROUP_TAIL_THREE = 3

/**
 * Maps one ASCII Base64 character to its 0..63 sextet value, or -1 if it is not a Base64 digit.
 * Accepts both the standard ('+', '/') and URL-safe ('-', '_') alphabets. Table-free (branch arithmetic).
 */
internal fun base64DecodeChar(c: Int): Int =
    when (c) {
        in 'A'.code..'Z'.code -> c - 'A'.code
        in 'a'.code..'z'.code -> c - 'a'.code + BASE64_LOWERCASE_OFFSET
        in '0'.code..'9'.code -> c - '0'.code + BASE64_DIGIT_OFFSET
        '+'.code, '-'.code -> BASE64_PLUS_VALUE
        '/'.code, '_'.code -> BASE64_SLASH_VALUE
        else -> -1
    }

/**
 * Number of ASCII characters [encodeBase64Into] produces for [byteCount] input bytes.
 * Padded output is always a multiple of 4; unpadded output drops the trailing '=' fillers.
 * With a positive [lineLength] the count includes a [lineSeparatorLength]-character separator between
 * every two lines (none after the last).
 */
fun base64EncodedLength(
    byteCount: Int,
    padded: Boolean = true,
    lineLength: Int = 0,
    lineSeparatorLength: Int = DEFAULT_LINE_SEPARATOR.length,
): Int {
    // As a Long: the text of 1.5 GiB is longer than an Int says, and a length that wrapped would pass a check of the space for it.
    val length = encodedLength(byteCount.toLong(), padded, lineLength, lineSeparatorLength)
    require(length <= Int.MAX_VALUE) { "$byteCount bytes make $length characters, more than one buffer holds" }
    return length.toInt()
}

private fun encodedLength(
    byteCount: Long,
    padded: Boolean,
    lineLength: Int,
    lineSeparatorLength: Int,
): Long {
    val unbroken =
        if (padded) {
            (byteCount + GROUP_TAIL_TWO) / BYTES_PER_GROUP * CHARS_PER_GROUP
        } else {
            val rem = byteCount % BYTES_PER_GROUP
            byteCount / BYTES_PER_GROUP * CHARS_PER_GROUP + if (rem == 0L) 0L else rem + 1
        }
    if (lineLength <= 0 || unbroken == 0L) return unbroken
    // A separator sits between lines, never after the last one.
    return unbroken + (unbroken - 1) / lineLength * lineSeparatorLength
}

/**
 * Worst-case number of bytes [decodeBase64Into] can produce for [charCount] input characters — i.e.
 * assuming no padding. Use it to size the destination buffer; the actual count may be smaller when the
 * input carries '=' padding. Every 4 chars decode to 3 bytes.
 */
fun base64DecodedMaxLength(charCount: Int): Int =
    charCount / CHARS_PER_GROUP * BYTES_PER_GROUP +
        when (charCount % CHARS_PER_GROUP) {
            GROUP_TAIL_TWO -> 1
            GROUP_TAIL_THREE -> 2
            else -> 0
        }

/**
 * Portable encode path: reads `length` source bytes from [this] (via the unchecked accessor) and emits
 * Base64 ASCII into [dest]. The caller has already range-checked the source.
 *
 * Writes each output char with an individual [WriteBuffer.writeByte]. Packing a full group's 4 chars
 * into a single `writeInt` was measured neutral on the JVM and regressed hex's `writeShort` variant
 * (`putInt`/`putShort` on a direct ByteBuffer is no cheaper than the byte puts), so the simple per-byte
 * path stays. The native buffers bypass this via the C path (see NativeBase64.kt); this is the fallback
 * they share too.
 */
internal fun ReadBuffer.encodeBase64Common(
    srcOffset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
    dest: WriteBuffer,
) {
    val alphabet = if (urlSafe) BASE64_URL_ALPHABET else BASE64_STD_ALPHABET
    val fullEnd = srcOffset + length / BYTES_PER_GROUP * BYTES_PER_GROUP
    var idx = srcOffset
    while (idx < fullEnd) {
        val b0 = getUnchecked(idx).toInt() and BufferConstants.BYTE_MASK
        val b1 = getUnchecked(idx + 1).toInt() and BufferConstants.BYTE_MASK
        val b2 = getUnchecked(idx + 2).toInt() and BufferConstants.BYTE_MASK
        dest.writeByte(alphabet[b0 ushr SHIFT_TWO].code.toByte())
        dest.writeByte(alphabet[((b0 and LOW_TWO_BITS) shl SHIFT_FOUR) or (b1 ushr SHIFT_FOUR)].code.toByte())
        dest.writeByte(alphabet[((b1 and LOW_FOUR_BITS) shl SHIFT_TWO) or (b2 ushr SEXTET_BITS)].code.toByte())
        dest.writeByte(alphabet[b2 and SEXTET_MASK].code.toByte())
        idx += BYTES_PER_GROUP
    }
    when ((srcOffset + length) - fullEnd) {
        1 -> {
            val b0 = getUnchecked(fullEnd).toInt() and BufferConstants.BYTE_MASK
            dest.writeByte(alphabet[b0 ushr SHIFT_TWO].code.toByte())
            dest.writeByte(alphabet[(b0 and LOW_TWO_BITS) shl SHIFT_FOUR].code.toByte())
            if (padded) {
                dest.writeByte(BASE64_PAD.toByte())
                dest.writeByte(BASE64_PAD.toByte())
            }
        }
        2 -> {
            val b0 = getUnchecked(fullEnd).toInt() and BufferConstants.BYTE_MASK
            val b1 = getUnchecked(fullEnd + 1).toInt() and BufferConstants.BYTE_MASK
            dest.writeByte(alphabet[b0 ushr SHIFT_TWO].code.toByte())
            dest.writeByte(alphabet[((b0 and LOW_TWO_BITS) shl SHIFT_FOUR) or (b1 ushr SHIFT_FOUR)].code.toByte())
            dest.writeByte(alphabet[(b1 and LOW_FOUR_BITS) shl SHIFT_TWO].code.toByte())
            if (padded) dest.writeByte(BASE64_PAD.toByte())
        }
    }
}

/** The longest trailing run of '=' that can still be padding (RFC 4648 s4 allows one or two). */
private const val MAX_PAD = 2

/**
 * Validates the shape of a Base64 string of [length] bytes read through [getByte] from [srcOffset] and returns the
 * number of leading data characters (the length without its trailing '=' padding).
 *
 * RFC 4648 s3.3 requires a decoder to reject any character outside the alphabet, and '=' is outside the alphabet
 * except as the trailing pad of the final quantum. So this rejects: three or more trailing '=', padding that does not
 * complete a 4-character quantum (`Zg=`, `Zm9v=`), and a data run of length 1 mod 4 (no input encodes to it). A '='
 * anywhere before the trailing run is left for the decode loop to reject as the non-alphabet character it is.
 * Missing padding (`Zg`) stays accepted: RFC 4648 s3.2 lets an implementation omit it.
 *
 * @throws IllegalArgumentException if the shape is not that of a Base64 encoding.
 */
internal inline fun base64DataLength(
    srcOffset: Int,
    length: Int,
    getByte: (Int) -> Byte,
): Int {
    var pads = 0
    while (pads <= MAX_PAD &&
        pads < length &&
        (getByte(srcOffset + length - 1 - pads).toInt() and BufferConstants.BYTE_MASK) == BASE64_PAD
    ) {
        pads++
    }
    if (pads > MAX_PAD) throw IllegalArgumentException("invalid base64 padding: more than $MAX_PAD '=' at the end")
    if (pads > 0 && length % CHARS_PER_GROUP != 0) {
        throw IllegalArgumentException("invalid base64 padding: $length characters with trailing '=' is not a whole number of quanta")
    }
    val dataLength = length - pads
    if (dataLength % CHARS_PER_GROUP == 1) {
        throw IllegalArgumentException("invalid base64 length: $dataLength data characters cannot be the encoding of any input")
    }
    return dataLength
}

/**
 * Portable decode fallback: reads `length` Base64 ASCII source bytes via [getByte] and emits the decoded
 * bytes via [putByte]. Accepts both alphabets, and padding that is complete or absent. The caller has already
 * range-checked the source.
 *
 * @throws IllegalArgumentException if the shape is not a Base64 encoding (see [base64DataLength]) or a source byte is
 *   not a Base64 digit.
 */
internal inline fun decodeBase64Fallback(
    srcOffset: Int,
    length: Int,
    getByte: (Int) -> Byte,
    putByte: (Byte) -> Unit,
) {
    val dataLength = base64DataLength(srcOffset, length, getByte)
    var acc = 0
    var bits = 0
    var i = 0
    while (i < dataLength) {
        val c = getByte(srcOffset + i).toInt() and BufferConstants.BYTE_MASK
        i++
        val v = base64DecodeChar(c)
        if (v < 0) {
            throw IllegalArgumentException("invalid base64 character at index ${srcOffset + i - 1}")
        }
        acc = (acc shl SEXTET_BITS) or v
        bits += SEXTET_BITS
        if (bits >= OCTET_BITS) {
            bits -= OCTET_BITS
            putByte(((acc ushr bits) and BufferConstants.BYTE_MASK).toByte())
        }
    }
}

// region public relative convenience

/**
 * Relative: Base64-encodes this buffer's remaining bytes into [dest], advancing this buffer's [position]
 * to its [limit] and [dest]'s position by the encoded length.
 *
 * @param dest destination buffer that receives the ASCII Base64 bytes
 * @param urlSafe use the URL-safe alphabet ('-' '_') instead of the standard one ('+' '/')
 * @param padded append '=' padding so the output length is a multiple of 4
 * @param lineLength when positive, break the output into lines of this many characters (a multiple of 4)
 *   joined by [lineSeparator], none after the last line; see the absolute overload
 * @param lineSeparator the ASCII text between lines
 */
fun ReadBuffer.encodeBase64Into(
    dest: WriteBuffer,
    urlSafe: Boolean = false,
    padded: Boolean = true,
    lineLength: Int = 0,
    lineSeparator: CharSequence = DEFAULT_LINE_SEPARATOR,
): WriteBuffer {
    val start = position()
    val length = remaining()
    encodeBase64Into(dest, start, length, urlSafe, padded, lineLength, lineSeparator)
    position(start + length)
    return dest
}

/**
 * Relative: Base64-decodes this buffer's remaining ASCII bytes into [dest], advancing this buffer's
 * [position] to its [limit] and [dest]'s position by the decoded length.
 *
 * Accepts both alphabets and tolerates missing padding.
 *
 * @throws IllegalArgumentException if a byte is not a Base64 digit, or the padding or length is malformed
 *   (see [base64DataLength]): `Zg=`, `Zm9v=`, `Zg==Zg==`, `Z`.
 */
fun ReadBuffer.decodeBase64Into(dest: WriteBuffer): WriteBuffer {
    val start = position()
    val length = remaining()
    decodeBase64Into(dest, start, length)
    position(start + length)
    return dest
}

// endregion

/** Between wrapped lines unless told otherwise: LF, as PEM (RFC 7468) writes it. MIME wants "\r\n". */
const val DEFAULT_LINE_SEPARATOR: String = "\n"

/**
 * The line-wrapped encode: checks the whole output fits before writing a byte, then encodes one line's worth of
 * input at a time through [encodeBase64IntoPlatform], so every line takes the platform's fast path. A line's input is
 * a multiple of 3 bytes, so '=' padding can only fall on the last line.
 */
internal fun ReadBuffer.encodeBase64WrappedInto(
    dest: WriteBuffer,
    offset: Int,
    length: Int,
    urlSafe: Boolean,
    padded: Boolean,
    lineLength: Int,
    lineSeparator: CharSequence,
) {
    require(lineLength > 0 && lineLength % CHARS_PER_GROUP == 0) {
        "lineLength must be a positive multiple of $CHARS_PER_GROUP, was $lineLength"
    }
    require(lineSeparator.isNotEmpty()) { "lineSeparator must not be empty" }
    for (i in lineSeparator.indices) {
        require(lineSeparator[i].code < ASCII_LIMIT) { "lineSeparator must be ASCII" }
    }
    val total = base64EncodedLength(length, padded, lineLength, lineSeparator.length)
    if (total > dest.remaining()) {
        throw BufferOverflowException(
            "Buffer overflow: cannot write $total byte(s) at position ${dest.position()} " +
                "(limit=${dest.limit()}, remaining=${dest.remaining()})",
        )
    }
    val lineBytes = lineLength / CHARS_PER_GROUP * BYTES_PER_GROUP
    var done = 0
    while (done < length) {
        if (done > 0) {
            for (i in lineSeparator.indices) dest.writeByte(lineSeparator[i].code.toByte())
        }
        val count = minOf(lineBytes, length - done)
        encodeBase64IntoPlatform(dest, offset + done, count, urlSafe, padded)
        done += count
    }
}

private const val ASCII_LIMIT = 0x80
