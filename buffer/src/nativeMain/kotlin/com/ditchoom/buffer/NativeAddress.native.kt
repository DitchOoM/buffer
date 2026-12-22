@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.ditchoom.buffer

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.toLong
import kotlinx.cinterop.usePinned

@PublishedApi
internal actual val arraysCanBePinned: Boolean = true

@PublishedApi
internal actual inline fun <R> usePinnedAddress(
    array: ByteArray,
    offset: Int,
    block: (address: Long) -> R,
): R = array.usePinned { pinned -> block(pinned.addressOf(offset).toLong()) }

/** The call itself is the use: a suspended caller keeps [owner] for it. */
@PublishedApi
internal actual fun keepReachable(owner: Any) = Unit
