package com.ditchoom.buffer.benchmark

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.NativeMemoryAccess
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.writeBytes
import kotlinx.benchmark.Benchmark
import kotlinx.benchmark.BenchmarkMode
import kotlinx.benchmark.BenchmarkTimeUnit
import kotlinx.benchmark.Measurement
import kotlinx.benchmark.Mode
import kotlinx.benchmark.OutputTimeUnit
import kotlinx.benchmark.Scope
import kotlinx.benchmark.Setup
import kotlinx.benchmark.State
import kotlinx.benchmark.Warmup

/**
 * Baseline benchmarks for buffer operations.
 * These establish performance baselines before optimizations.
 *
 * Benchmarks are consistent with AndroidBufferBenchmark for cross-platform comparison.
 * All benchmarks return values to prevent dead code elimination.
 */
@State(Scope.Benchmark)
@Warmup(iterations = 3)
@Measurement(iterations = 5)
@BenchmarkMode(Mode.Throughput)
@OutputTimeUnit(BenchmarkTimeUnit.SECONDS)
open class BufferBaselineBenchmark {
    private val smallBufferSize = 1024
    private val largeBufferSize = 64 * 1024

    private lateinit var heapBuffer: PlatformBuffer
    private lateinit var directBuffer: PlatformBuffer
    private lateinit var largeDirectBuffer: PlatformBuffer
    private lateinit var sourceBuffer: PlatformBuffer
    private lateinit var testData: ByteArray

    @Setup
    fun setup() {
        heapBuffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        // Use Heap for buffers that would be Direct - isolates the WASM optimizer bug.
        // These intentionally stay managed() until the WASM optimizer crash is resolved upstream.
        directBuffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        largeDirectBuffer = BufferFactory.managed().allocate(largeBufferSize.bytes)
        sourceBuffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        testData = ByteArray(smallBufferSize) { it.toByte() }

        // Pre-fill source buffer for bulk write operations
        sourceBuffer.writeBytes(testData)
        sourceBuffer.resetForRead()
    }

    // --- Allocation Benchmarks ---

    @Benchmark
    fun allocateHeap(): PlatformBuffer = BufferFactory.managed().allocate(smallBufferSize.bytes)

    // DISABLED: Causes stack overflow in WASM production builds due to optimizer bug
    // @Benchmark
    // fun allocateDirect(): PlatformBuffer = BufferFactory.Default.allocate(smallBufferSize)

    // --- Read/Write Int (representative of primitive operations) ---

    @Benchmark
    fun readWriteIntHeap(): Long {
        heapBuffer.resetForWrite()
        repeat(smallBufferSize / Int.SIZE_BYTES) { heapBuffer.writeInt(it) }
        heapBuffer.resetForRead()
        var sum = 0L
        repeat(smallBufferSize / Int.SIZE_BYTES) { sum += heapBuffer.readInt() }
        return sum
    }

    @Benchmark
    fun readWriteIntDirect(): Long {
        directBuffer.resetForWrite()
        repeat(smallBufferSize / Int.SIZE_BYTES) { directBuffer.writeInt(it) }
        directBuffer.resetForRead()
        var sum = 0L
        repeat(smallBufferSize / Int.SIZE_BYTES) { sum += directBuffer.readInt() }
        return sum
    }

    // --- Bulk Operations (buffer-to-buffer, no ByteArray allocation in read path) ---

    @Benchmark
    fun bulkOperationsHeap(): Int {
        sourceBuffer.position(0)
        heapBuffer.resetForWrite()
        heapBuffer.write(sourceBuffer)
        heapBuffer.resetForRead()
        // Return first int to prevent DCE without allocating new objects
        return heapBuffer.readInt()
    }

    @Benchmark
    fun bulkOperationsDirect(): Int {
        sourceBuffer.position(0)
        directBuffer.resetForWrite()
        directBuffer.write(sourceBuffer)
        directBuffer.resetForRead()
        // Return first int to prevent DCE without allocating new objects
        return directBuffer.readInt()
    }

    // --- Large Buffer (64KB) ---

    @Benchmark
    fun largeBufferOperations(): Long {
        largeDirectBuffer.resetForWrite()
        repeat(largeBufferSize / Long.SIZE_BYTES) { largeDirectBuffer.writeLong(it.toLong()) }
        largeDirectBuffer.resetForRead()
        var sum = 0L
        repeat(largeBufferSize / Long.SIZE_BYTES) { sum += largeDirectBuffer.readLong() }
        return sum
    }

    // --- Mixed Operations (realistic usage pattern) ---

    @Benchmark
    fun mixedOperations(): Long {
        directBuffer.resetForWrite()
        repeat(MIXED_OPS_ITERATIONS) {
            directBuffer.writeByte(1)
            directBuffer.writeShort(2)
            directBuffer.writeInt(INT_VALUE)
            directBuffer.writeLong(LONG_VALUE)
        }
        directBuffer.resetForRead()
        var sum = 0L
        repeat(MIXED_OPS_ITERATIONS) {
            sum += directBuffer.readByte()
            sum += directBuffer.readShort()
            sum += directBuffer.readInt()
            sum += directBuffer.readLong()
        }
        return sum
    }

    // --- Slice ---
    // Note: This benchmark creates new buffer objects each iteration.
    // On native platforms, this may cause memory pressure at high iteration counts.

    @Benchmark
    fun sliceBuffer(): Int {
        directBuffer.resetForWrite()
        directBuffer.write(sourceBuffer.also { it.position(0) })
        directBuffer.resetForRead()
        val slice = directBuffer.slice()
        // Read first byte to prevent DCE and ensure slice was created
        return slice.readByte().toInt()
    }

    // --- Native Address Lookup (JVM/Android only) ---
    // Measures performance of getting native memory address from DirectByteBuffer
    // JVM: Uses cached reflection Field lookup
    // Android 33+: Uses MethodHandle optimization
    // Note: Only works on JVM/Android where NativeMemoryAccess is implemented

    @Benchmark
    fun nativeAddressLookupCached(): Long {
        // Access cached nativeAddress (lazy property already initialized)
        val access = directBuffer as? NativeMemoryAccess ?: return 0L
        return access.nativeAddress
    }

    @Benchmark
    fun nativeAddressLookupFresh(): Long {
        // Create new buffer and access nativeAddress (not cached)
        // Use Heap to avoid exhausting WASM LinearMemoryAllocator
        val buffer = BufferFactory.managed().allocate(smallBufferSize.bytes)
        val access = buffer as? NativeMemoryAccess ?: return 0L
        return access.nativeAddress
    }

    private companion object {
        private const val MIXED_OPS_ITERATIONS = 64
        private const val INT_VALUE = 3
        private const val LONG_VALUE = 4L
    }
}
