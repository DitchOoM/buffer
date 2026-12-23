@file:OptIn(com.ditchoom.buffer.InternalBufferApi::class)

package com.ditchoom.buffer.pool

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.ReadWriteBuffer
import com.ditchoom.buffer.Utf8
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.crc32
import com.ditchoom.buffer.hashRange
import com.ditchoom.buffer.indexOf
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.regionEquals
import com.ditchoom.buffer.shared
import com.ditchoom.buffer.validateUtf8
import kotlin.test.Test
import kotlin.time.TimeSource

/**
 * Which function runs in bulk on which memory kind: ns per byte of each public scan/copy/compare over 64 KiB, per memory kind.
 * Prints PROBE lines; asserts nothing. A measurement and not a gate, so it is compiled only with `-PnativeReleaseTests`.
 */
class BulkProbe {
    private val size = 64 * 1024

    private fun fresh(factory: BufferFactory): PlatformBuffer {
        val b = factory.allocate(size.bytes)
        for (i in 0 until size) b.writeByte((i % 100 + 1).toByte()) // ASCII 1..100, never 0xFE
        b.resetForRead()
        return b
    }

    // The best of seven batches: the machine is shared, so the minimum is the one number that load does not inflate.
    private inline fun nsPerByte(
        rounds: Int,
        body: () -> Unit,
    ): Double {
        repeat(rounds / 2 + 1) { body() }
        var best = Double.MAX_VALUE
        repeat(7) {
            val t = TimeSource.Monotonic.markNow()
            repeat(rounds / 7 + 1) { body() }
            best = minOf(best, t.elapsedNow().inWholeNanoseconds.toDouble() / (rounds / 7 + 1) / size)
        }
        return best
    }

    private fun probe(
        kind: String,
        a: ReadWriteBuffer,
        b: ReadWriteBuffer,
        c: ReadWriteBuffer,
        sink: IntArray,
    ) {
        val rounds = 300

        fun line(
            fn: String,
            v: Double,
        ) = println("PROBE kind=$kind fn=$fn ns/B=${(v * 1000).toLong() / 1000.0}")
        val needle = 0xFE.toByte()
        line(
            "indexOf(Byte)",
            nsPerByte(rounds) {
                a.position(0)
                sink[0] += a.indexOf(needle)
            },
        )
        line(
            "indexOf(Long)",
            nsPerByte(rounds) {
                a.position(0)
                sink[0] += a.indexOf(0x7172737475767778L)
            },
        )
        line(
            "indexOf(Int)",
            nsPerByte(rounds) {
                a.position(0)
                sink[0] += a.indexOf(0x71727374)
            },
        )
        val pat = (c as ReadBuffer)
        line(
            "mismatch",
            nsPerByte(rounds) {
                a.position(0)
                b.position(0)
                sink[0] += a.mismatch(b)
            },
        )
        line(
            "contentEquals",
            nsPerByte(rounds) {
                a.position(0)
                b.position(0)
                if (a.contentEquals(b)) sink[0]++
            },
        )
        line("regionEquals", nsPerByte(rounds) { if (a.regionEquals(0, b, 0, size)) sink[0]++ })
        line("crc32", nsPerByte(rounds) { sink[0] += a.crc32(0, size).toInt() })
        line("hashRange", nsPerByte(rounds) { sink[0] += a.hashRange(0, size).toInt() })
        line("validateUtf8", nsPerByte(rounds) { sink[0] += a.validateUtf8(0, size).hashCode() })
        line(
            "readText(Strict)",
            nsPerByte(rounds / 3) {
                a.position(0)
                sink[0] += a.readText(size, Utf8.Strict).length
            },
        )
        line(
            "fill(Byte)",
            nsPerByte(rounds) {
                c.position(0)
                c.fill(7)
            },
        )
        line(
            "write(ReadBuffer)",
            nsPerByte(rounds) {
                c.position(0)
                a.position(0)
                c.write(a)
            },
        )
        line(
            "write(src,off,len)",
            nsPerByte(rounds) {
                c.position(0)
                c.write(a, 0, size)
            },
        )
        line("moveWithin", nsPerByte(rounds) { c.moveWithin(0, size / 2, size / 2) })
        line(
            "xorMask",
            nsPerByte(rounds) {
                c.position(0)
                c.xorMask(0x01020304)
            },
        )
        sink[0] += pat.hashCode()
    }

    @Test
    fun probeAllKinds() {
        val sink = IntArray(1)
        val kinds = linkedMapOf<String, () -> Triple<ReadWriteBuffer, ReadWriteBuffer, ReadWriteBuffer>>()
        kinds["Default"] = { Triple(fresh(BufferFactory.Default), fresh(BufferFactory.Default), fresh(BufferFactory.Default)) }
        kinds["managed"] = { Triple(fresh(BufferFactory.managed()), fresh(BufferFactory.managed()), fresh(BufferFactory.managed())) }
        kinds["shared"] = { Triple(fresh(BufferFactory.shared()), fresh(BufferFactory.shared()), fresh(BufferFactory.shared())) }
        val pool = createBufferPool(factory = BufferFactory.Default)
        kinds["pooled"] = {
            fun p(): ReadWriteBuffer {
                val x = pool.acquire(size.bytes)
                x.resetForWrite()
                for (i in 0 until size) x.writeByte((i % 100 + 1).toByte())
                x.resetForRead()
                return x
            }
            Triple(p(), p(), p())
        }
        kinds["slice(Default)"] = {
            fun s(): ReadWriteBuffer {
                val base = BufferFactory.Default.allocate((size + 64).bytes)
                for (i in 0 until size + 64) base.writeByte(((i - 32) % 100 + 1).toByte())
                base.resetForRead()
                return base.slice(32, size) as ReadWriteBuffer
            }
            Triple(s(), s(), s())
        }
        for ((kind, make) in kinds) {
            val (a, b, c) = make()
            try {
                probe(kind, a, b, c, sink)
            } catch (e: Throwable) {
                println("PROBE kind=$kind failed: ${e::class.simpleName}: ${e.message}")
            }
        }
        println("PROBE sink=${sink[0]}")
    }
}
