@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.nio.ByteBuffer

// FFM implementation for Java 21+ (shadows the Unsafe version in jvmMain via the multi-release JAR).
//
// A single global-scope segment spanning all addressable memory. Because its scope is the GLOBAL
// session — which can never be closed — segment.get() carries no per-access liveness check: the JIT
// proves it always valid and folds it away, so reads compile to the same bare load as Unsafe, but
// through the supported FFM API (no sun.misc.Unsafe, no --add-opens). This is the JDK-blessed
// replacement for the Unsafe memory accessors. Layouts are native byte order; callers adjust.
private val EVERYTHING: MemorySegment = MemorySegment.NULL.reinterpret(Long.MAX_VALUE)

internal fun directGetByte(address: Long): Byte = EVERYTHING.get(ValueLayout.JAVA_BYTE, address)

internal fun directGetLong(address: Long): Long = EVERYTHING.get(ValueLayout.JAVA_LONG_UNALIGNED, address)

// Write mirror of directGetByte. EVERYTHING is global-scope, so set() carries no per-access liveness
// check — the same folded-away bare store Unsafe would do, through the supported FFM API.
internal fun directPutByte(
    address: Long,
    value: Byte,
): Unit = EVERYTHING.set(ValueLayout.JAVA_BYTE, address, value)

// See UncheckedLongAccess.kt (jvmCommonMain). Same JVM class as the jvmMain file, so it has every
// function that one has.
internal fun uncheckedBaseAddress(buffer: ByteBuffer): Long =
    if (buffer.isDirect) MemorySegment.ofBuffer(buffer.duplicate().apply { position(0) }).address() else 0L

internal fun uncheckedGetLong(address: Long): Long = EVERYTHING.get(ValueLayout.JAVA_LONG_UNALIGNED, address)

internal fun uncheckedPutLong(
    address: Long,
    value: Long,
): Unit = EVERYTHING.set(ValueLayout.JAVA_LONG_UNALIGNED, address, value)
