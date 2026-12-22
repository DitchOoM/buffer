package com.ditchoom.buffer

@PublishedApi
internal actual val arraysCanBePinned: Boolean = false

@PublishedApi
internal actual inline fun <R> usePinnedAddress(
    array: ByteArray,
    offset: Int,
    block: (address: Long) -> R,
): R = throw UnsupportedOperationException("This platform cannot pin an array; withNativeAddress stages it")

/** The call itself is the use. */
@PublishedApi
internal actual fun keepReachable(owner: Any) = Unit
