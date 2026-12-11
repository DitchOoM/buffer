package com.ditchoom.buffer

import androidx.benchmark.BlackHole
import androidx.benchmark.ExperimentalBlackHoleApi
import androidx.benchmark.junit4.BenchmarkRule
import androidx.benchmark.junit4.measureRepeated
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Android-specific benchmarks using AndroidX Benchmark library.
 *
 * Run benchmarks only:
 * ./gradlew connectedBenchmarkAndroidTest
 *   -Pandroid.testInstrumentationRunnerArguments.class=com.ditchoom.buffer.AndroidBufferBenchmark
 *
 * Run all instrumented tests (includes benchmarks):
 * ./gradlew connectedBenchmarkAndroidTest
 *
 * All benchmarks use BlackHole.consume() to prevent dead code elimination.
 * Benchmarks are consistent with BufferBaselineBenchmark for cross-platform comparison.
 */
@OptIn(ExperimentalBlackHoleApi::class)
@RunWith(AndroidJUnit4::class)
@LargeTest
class AndroidBufferBenchmark {
    @get:Rule
    val benchmarkRule = BenchmarkRule()

    private val smallBufferSize = 1024
    private val largeBufferSize = 64 * 1024

    // --- Allocation Benchmarks ---

    @Test
    fun allocateHeap() {
        benchmarkRule.measureRepeated {
            BlackHole.consume(BufferFactory.managed().allocate(smallBufferSize.bytes))
        }
    }

    @Test
    fun allocateDirect() {
        benchmarkRule.measureRepeated {
            BlackHole.consume(BufferFactory.Default.allocate(smallBufferSize.bytes))
        }
    }

    // --- Read/Write Int (representative of primitive operations) ---

    @Test
    fun readWriteIntHeap() {
        val buffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            buffer.resetForWrite()
            repeat(smallBufferSize / 4) { buffer.writeInt(it) }
            buffer.resetForRead()
            var sum = 0L
            repeat(smallBufferSize / 4) { sum += buffer.readInt() }
            BlackHole.consume(sum)
        }
    }

    @Test
    fun readWriteIntDirect() {
        val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            buffer.resetForWrite()
            repeat(smallBufferSize / 4) { buffer.writeInt(it) }
            buffer.resetForRead()
            var sum = 0L
            repeat(smallBufferSize / 4) { sum += buffer.readInt() }
            BlackHole.consume(sum)
        }
    }

    // --- Bulk Operations (buffer-to-buffer, no ByteArray allocation in read path) ---

    @Test
    fun bulkOperationsHeap() {
        val sourceBuffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        sourceBuffer.writeBytes(ByteArray(smallBufferSize) { it.toByte() })
        sourceBuffer.resetForRead()
        val buffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            sourceBuffer.position(0)
            buffer.resetForWrite()
            buffer.write(sourceBuffer)
            buffer.resetForRead()
            BlackHole.consume(buffer.slice())
        }
    }

    @Test
    fun bulkOperationsDirect() {
        val sourceBuffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        sourceBuffer.writeBytes(ByteArray(smallBufferSize) { it.toByte() })
        sourceBuffer.resetForRead()
        val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            sourceBuffer.position(0)
            buffer.resetForWrite()
            buffer.write(sourceBuffer)
            buffer.resetForRead()
            BlackHole.consume(buffer.slice())
        }
    }

    // --- Large Buffer (64KB) ---

    @Test
    fun largeBufferOperations() {
        val buffer = BufferFactory.Default.allocate(largeBufferSize.bytes)
        benchmarkRule.measureRepeated {
            buffer.resetForWrite()
            repeat(largeBufferSize / 8) { buffer.writeLong(it.toLong()) }
            buffer.resetForRead()
            var sum = 0L
            repeat(largeBufferSize / 8) { sum += buffer.readLong() }
            BlackHole.consume(sum)
        }
    }

    // --- Mixed Operations (realistic usage pattern) ---

    @Test
    fun mixedOperations() {
        val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            buffer.resetForWrite()
            repeat(64) {
                buffer.writeByte(1)
                buffer.writeShort(2)
                buffer.writeInt(3)
                buffer.writeLong(4)
            }
            buffer.resetForRead()
            var sum = 0L
            repeat(64) {
                sum += buffer.readByte()
                sum += buffer.readShort()
                sum += buffer.readInt()
                sum += buffer.readLong()
            }
            BlackHole.consume(sum)
        }
    }

    // --- Native Address Lookup ---
    // Measures performance of getting native memory address from DirectByteBuffer
    // On Android 33+, uses MethodHandle optimization; older versions use reflection

    @Test
    fun nativeAddressLookup() {
        val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        val directBuffer =
            buffer as? NativeMemoryAccess
                ?: throw IllegalStateException("Direct buffer should implement NativeMemoryAccess")
        benchmarkRule.measureRepeated {
            // Access nativeAddress repeatedly to measure lookup performance
            // Note: nativeAddress is lazy, so first access caches the value
            // This benchmark measures the cached access performance
            BlackHole.consume(directBuffer.nativeAddress)
        }
    }

    @Test
    fun nativeAddressLookupFresh() {
        // Measures fresh address lookup (not cached) by creating new buffers
        benchmarkRule.measureRepeated {
            val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
            val directBuffer = buffer as NativeMemoryAccess
            BlackHole.consume(directBuffer.nativeAddress)
        }
    }

    // --- Slice ---

    @Test
    fun sliceBuffer() {
        val sourceBuffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        sourceBuffer.writeBytes(ByteArray(smallBufferSize) { it.toByte() })
        sourceBuffer.resetForRead()
        val buffer = BufferFactory.Default.allocate(smallBufferSize.bytes)
        benchmarkRule.measureRepeated {
            sourceBuffer.position(0)
            buffer.resetForWrite()
            buffer.write(sourceBuffer)
            buffer.resetForRead()
            BlackHole.consume(buffer.slice())
        }
    }
}
