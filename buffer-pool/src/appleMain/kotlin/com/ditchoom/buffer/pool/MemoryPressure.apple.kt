@file:OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.MiB
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toLong
import platform.darwin.DISPATCH_MEMORYPRESSURE_CRITICAL
import platform.darwin.DISPATCH_MEMORYPRESSURE_WARN
import platform.darwin.DISPATCH_SOURCE_TYPE_MEMORYPRESSURE
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_resume
import platform.darwin.dispatch_source_create
import platform.darwin.dispatch_source_get_data
import platform.darwin.dispatch_source_set_event_handler
import platform.darwin.dispatch_source_t
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

// qos_class_t QOS_CLASS_UTILITY (<sys/qos.h>), which K/N does not export as a constant.
private const val QOS_CLASS_UTILITY: Long = 0x11

private val started = AtomicInt(0)

// The source lives as long as the process; this keeps a reference so nothing releases it.
private var source: dispatch_source_t = null

// DISPATCH_SOURCE_TYPE_MEMORYPRESSURE works on every Apple OS without UIKit (macOS, command-line tools included),
// which the UIApplicationDidReceiveMemoryWarning notification does not. Created at the first slab birth, handler on
// a utility-QoS queue.
internal actual fun startMemoryPressureTrimming() {
    if (!started.compareAndSet(0, 1)) return
    val queue = dispatch_get_global_queue(QOS_CLASS_UTILITY, 0u)
    val created =
        dispatch_source_create(
            DISPATCH_SOURCE_TYPE_MEMORYPRESSURE,
            0u,
            (DISPATCH_MEMORYPRESSURE_WARN or DISPATCH_MEMORYPRESSURE_CRITICAL).toULong(),
            queue,
        )
    dispatch_source_set_event_handler(created) {
        val pool = IoBufferPool.existing() ?: return@dispatch_source_set_event_handler
        if (dispatch_source_get_data(created) and DISPATCH_MEMORYPRESSURE_CRITICAL.toULong() != 0uL) pool.trim() else pool.trim(1.MiB)
    }
    source = created
    dispatch_resume(created)
}

// pthread_t is a pointer on Apple platforms.
internal actual fun currentThreadHint(): Int =
    platform.posix
        .pthread_self()
        .toLong()
        .let { (it xor (it ushr 32)).toInt() }
