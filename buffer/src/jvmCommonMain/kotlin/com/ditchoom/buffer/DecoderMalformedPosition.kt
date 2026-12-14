package com.ditchoom.buffer

/**
 * True when this runtime's `CharsetDecoder` leaves the input position at the start of a malformed region it reports
 * (the JDK). False where it has already consumed the region and keeps a partial sequence in its own state (Android's
 * ICU decoders).
 */
internal expect val decoderReportsMalformedAtItsStart: Boolean
