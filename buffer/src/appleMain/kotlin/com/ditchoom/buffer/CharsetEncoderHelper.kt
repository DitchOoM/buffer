package com.ditchoom.buffer

import kotlinx.cinterop.UnsafeNumber
import platform.Foundation.NSData
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.dataUsingEncoding

/**
 * Encodes [text] as UTF-8 via Foundation, without crashing on unrepresentable input.
 *
 * `NSString.dataUsingEncoding` returns `null` for any unpaired UTF-16 surrogate (`allowLossyConversion`
 * does not change this). The fallback substitutes U+FFFD via Kotlin's encoder, matching
 * [ByteArrayBuffer], JS, and WASM, and what [CharSequence.utf8Size] sizes.
 */
internal fun encodeUtf8ToNSData(text: CharSequence): NSData =
    encodeUtf8ToNSDataOrNull(text) ?: text.toString().encodeToByteArray().toNSData()

/**
 * [encodeUtf8ToNSData] without the substitution: `null` exactly when Foundation refuses the text, which it does for an
 * unpaired surrogate, so it is the strict write's one-pass check.
 */
@OptIn(UnsafeNumber::class)
internal fun encodeUtf8ToNSDataOrNull(text: CharSequence): NSData? {
    val string =
        if (text is String) {
            @Suppress("CAST_NEVER_SUCCEEDS")
            text as NSString
        } else {
            @Suppress("CAST_NEVER_SUCCEEDS")
            text.toString() as NSString
        }
    return string.dataUsingEncoding(NSUTF8StringEncoding)
}
