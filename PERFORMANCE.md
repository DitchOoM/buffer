# Performance Guide

This document provides benchmark results and optimization guidelines for the buffer library across all supported platforms.

## Benchmark Results

Benchmarks run on:
- **JVM/JS/WasmJS/Native**: MacBook Air M2, 16GB RAM, JDK 21
- **JavaScript**: Node.js v22
- **WasmJS**: Node.js v22 with WASM runtime
- **Native**: macOS ARM64 (Apple Silicon)
- **Android**: results are from more than one device — see each section's caption (Pixel 6 / API 35 for the platform tables below; Realme RMX3933 / Android 14 / API 34 for the VarHandle section)

### Platform Comparison

| Benchmark | JVM | JS | WasmJS | macOS ARM64 |
|-----------|-----|-----|--------|-------------|
| Heap Allocation | 7.6M ops/s | 5.3M ops/s | 21.3M ops/s | 3.2M ops/s |
| Direct Allocation | 1.3M ops/s | 5.3M ops/s | 21.7M ops/s | 3.2M ops/s |
| Bulk Operations (Direct) | 56.3M ops/s | 10.3M ops/s | 13.6M ops/s | 17.2M ops/s |
| Bulk Operations (Heap) | 46.1M ops/s | 10.5M ops/s | 12.6M ops/s | 17.5M ops/s |
| Read/Write Int (Direct) | 4.4M ops/s | 36K ops/s | 111K ops/s | 85K ops/s |
| Read/Write Int (Heap) | 4.4M ops/s | 38K ops/s | 74K ops/s | 92K ops/s |
| Large Buffer (64KB) | 156K ops/s | 386 ops/s | 1.6K ops/s | 2.3K ops/s |
| Mixed Operations | 5.1M ops/s | 26K ops/s | 130K ops/s | 115K ops/s |
| Slice | 54.1M ops/s | 2.4M ops/s | 7.6M ops/s | 17.6M ops/s |

### Detailed Results by Platform

#### JVM

| Benchmark | ops/sec | Error |
|-----------|---------|-------|
| allocateHeap | 7,602,037 | ±339K |
| allocateDirect | 1,271,719 | ±407K |
| bulkOperationsDirect | 56,342,344 | ±1.0M |
| bulkOperationsHeap | 46,142,390 | ±763K |
| readWriteIntDirect | 4,421,143 | ±94K |
| readWriteIntHeap | 4,402,796 | ±63K |
| largeBufferOperations | 155,721 | ±2.7K |
| mixedOperations | 5,069,592 | ±70K |
| sliceBuffer | 54,074,331 | ±979K |

#### JavaScript (Node.js)

| Benchmark | ops/sec | Error |
|-----------|---------|-------|
| allocateHeap | 5,251,373 | ±49K |
| allocateDirect | 5,259,732 | ±37K |
| bulkOperationsDirect | 10,343,060 | ±87K |
| bulkOperationsHeap | 10,465,098 | ±96K |
| readWriteIntDirect | 36,281 | ±641 |
| readWriteIntHeap | 38,390 | ±510 |
| largeBufferOperations | 386 | ±7 |
| mixedOperations | 26,144 | ±152 |
| sliceBuffer | 2,359,881 | ±51K |

#### WasmJS

> Measured 2025-12-30 on the M2 host above, before the Kotlin 2.4.20 upgrade. Bulk heap
> operations have since regressed — see [Kotlin 2.4.20: heap/direct divergence](#kotlin-2420-heapdirect-divergence).

| Benchmark | ops/sec | Error |
|-----------|---------|-------|
| allocateHeap | 21,255,491 | ±979K |
| allocateDirect | 21,719,620 | ±478K |
| bulkOperationsDirect | 13,627,390 | ±350K |
| bulkOperationsHeap | 12,608,759 | ±444K |
| readWriteIntDirect | 111,235 | ±2.3K |
| readWriteIntHeap | 73,799 | ±2.4K |
| largeBufferOperations | 1,587 | ±121 |
| mixedOperations | 129,720 | ±2.2K |
| sliceBuffer | 7,644,115 | ±517K |

##### Kotlin 2.4.20: heap/direct divergence

Kotlin 2.4.20 turns on Wasm array range checks by default ([KT-73452]). Measured as a
same-machine A/B of 2.4.0 against 2.4.20 (`bulk` + `wasmFast` configurations), bulk operations
over **heap** buffers regress while **`Pointer`-backed direct** buffers do not:

| Benchmark (64 KB) | 2.4.20 vs 2.4.0 |
|-------------------|-----------------|
| `xorMaskCopy64kHeap` | 0.43x |
| `xorMask64kHeap` | 0.53x |
| `contentEquals64kHeap` | 0.72x |
| `readWriteIntHeap` | 0.87x |
| `xorMask64kDirect` | 1.03x |
| `contentEquals64kDirect` | 1.24x |
| `indexOfLong64kDirectAligned` | 1.87x |
| `indexOfInt64kDirectAligned` | 2.07x |

`xorMask64kHeap` (0.53x) against `xorMask64kDirect` (1.03x) is the controlled pair: same
operation, same 64 KB, differing only in backing store, and neither crosses the JS boundary. On
the measuring host that is masking throughput of ~4.0 GB/s falling to ~2.1 GB/s. The median
across all 38 benchmarks is 0.97x, so most operations are unchanged.

Read these as ratios only. They come from a different (and noisier) machine than the tables
above, so the absolute figures are not comparable with them. The 2.4.20 side is two runs agreeing
within ~1%; the 2.4.0 side is a single run. Attribution to range checks is inferred from the
heap/direct split rather than proven — `readWriteIntDirect` (0.78x) and `fill64kDirect` (0.86x)
also regress and several direct paths get materially faster, so more than one codegen change is
in play. `-Xwasm-enable-array-range-checks=false` exists; whether it recovers the loss is
untested.

[KT-73452]: https://youtrack.jetbrains.com/issue/KT-73452

#### macOS ARM64 (Native)

| Benchmark | ops/sec | Error |
|-----------|---------|-------|
| allocateHeap | 3,227,222 | ±100K |
| allocateDirect | 3,237,938 | ±118K |
| bulkOperationsDirect | 17,246,375 | ±414K |
| bulkOperationsHeap | 17,491,069 | ±675K |
| readWriteIntDirect | 84,984 | ±4.3K |
| readWriteIntHeap | 92,092 | ±6.6K |
| largeBufferOperations | 2,282 | ±23 |
| mixedOperations | 114,938 | ±1.4K |
| sliceBuffer | 17,643,627 | ±530K |

#### Android (Pixel 6, API 35)

| Benchmark | Median (ns) | Runs |
|-----------|-------------|------|
| allocateHeap | 810 | 9,096 |
| allocateDirect | 1,195 | 6,143 |
| readWriteIntHeap | 7,587 | 1,008 |
| readWriteIntDirect | 7,657 | 1,002 |
| bulkOperationsHeap | 8,056 | 954 |
| bulkOperationsDirect | 5,827 | 1,330 |
| largeBufferOperations | 243,855 | 36 |
| mixedOperations | 64,152 | 119 |
| sliceBuffer | 5,746 | 1,329 |

## Deterministic Memory

`BufferFactory.deterministic()` provides buffers with guaranteed cleanup (no GC reliance).
Use `.use {}` for automatic resource management:

```kotlin
BufferFactory.deterministic().allocate(1024.bytes).use { buffer ->
    buffer.writeInt(42)
} // freed immediately
```

| Platform | Strategy |
|----------|----------|
| JVM 21+ | FFM Arena (Foreign Function & Memory API) |
| JVM 9-20 | DirectByteBuffer + Unsafe.invokeCleaner |
| Android | Unsafe.allocateMemory/freeMemory |
| Apple | MutableDataBuffer (ARC, already deterministic) |
| Linux | NativeBuffer (malloc/free, already deterministic) |
| WASM | LinearBuffer (linear memory, released back to `LinearMemoryAllocator`) |
| JS | JsBuffer (GC-managed, no alternative) |

## Secure Buffers (`buffer-crypto`)

For repeatedly held, fixed-size key material, **`secureFixedPool(size)` is the hot-path choice** — it
reuses pooled buffers (no native alloc/free per operation) while keeping the zero-init/wipe at
O(size). `SecurePoolBenchmark` (alloc → write a 32-byte key → free), ops/sec, higher is better:

| Strategy | JVM | macOS arm64 |
|----------|-----|-------------|
| `BufferFactory.deterministic()` (no secure layer, baseline) | 7,270,877 | 6,710,915 |
| **`secureFixedPool(32)`** | **7,235,088** | **6,906,352** |
| `deterministic().secure()` (non-pooled) | 4,216,004 | 5,453,803 |
| secure over a 64 KiB shared pool (O(capacity) wipe) | 34,227 | 945,480 |

Takeaways:
- `secureFixedPool` matches the plain-allocation baseline — the secure layer is essentially free —
  and is **1.7× (JVM) / 1.3× (Native)** faster than non-pooled `deterministic().secure()`. The two
  per-op wrappers (pooled + secure) do not dominate, even on Kotlin/Native.
- **Never pool key material in a large shared pool.** The wipe is O(capacity), so wiping a 64 KiB
  buffer to protect a 32-byte key is 211× (JVM) / 7× (Native) slower. `BufferPool.withSecureBuffer`
  is for convenience/correctness on an existing pool, not a hot path; reach for `secureFixedPool`.

## `BufferPool.io` against `LockFreeBufferPool` (B1, 2026-12-14)

`BufferPool.io` (native 64 KiB runs from 1 MiB slabs, one lock-free stack) against the multi-threaded pool over
`BufferFactory.Default` (`LockFreeBufferPool`, size-class stacks), `PoolChurnBenchmark` and `RawPoolBenchmark`
(`./gradlew :buffer:jmh`, JDK 21 FFM tier, `-f 1 -wi 3 -i 5 -prof gc`), Mac Studio (M-series, load average 5 to 14 from
other work). **Four rounds per cell, the two sides interleaved and the order alternating each round**; ops/s, medians
of the four rounds (individual rounds in the commit message).

One thread:

| Benchmark | LockFree / Default | `BufferPool.io` | io / lock-free | B/op (both) |
|---|---|---|---|---|
| `sameSizeHotLoop` (8 KiB acquire + release) | 86.7M | 101.7M | 1.17x | 0 |
| `mixedSizeChurn` (4 sizes held, odd offsets) | 9.5M | 12.2M | 1.29x | 344 |
| `interleavedChopAndLarge` | 11.0M | 14.6M | 1.33x | 344 |
| `RawPool.handle` (acquire handle + free) | 91.3M | 92.3M | 1.01x | 32 |
| `RawPool.raw` (acquireRaw + releaseRaw) | 98.1M | 115.6M | 1.18x | 0 |

Four threads on one shared pool (`-t 4`, every thread hammering the same stack head):

| Benchmark | LockFree / Default | `BufferPool.io` | io / lock-free |
|---|---|---|---|
| `sameSizeHotLoop` | 4.7M | 3.3M | 0.69x |
| `mixedSizeChurn` | 1.7M | 0.8M | 0.47x |
| `interleavedChopAndLarge` | 0.9M | 0.7M | 0.83x |
| `RawPool.handle` | 3.6M | 3.9M | 1.10x |
| `RawPool.raw` | 4.4M | 4.2M | 0.95x |

Reading: single-threaded the io pool is faster everywhere the pool is the cost (a take is a stack pop and a view that
was made at slab birth) and equal where the 32 B `PooledBuffer` handle dominates. The four-thread rows are
cache-line ping-pong on one stack head and **swing 30 to 70 percent between rounds on both sides** (lock-free
`RawPool.raw` ranged 2.3M to 14.2M across rounds), so they show no reliable winner; the low `mixedSizeChurn` result is
the one cell that held across all four rounds. A second three-round check with the idle and hit counters taken out of
the hot path moved io to 3.4M / 0.8M / 4.6M against lock-free 2.5M / 1.1M / 3.9M (`sameSizeHotLoop` / `mixedSizeChurn` /
`raw`), inside the same noise, so the counters are not the cause. Per the design (old Q11) there is **no per-loop
striping until a JFR of a real loop shows pool-head contention**; socket's S1 step carries that check.

Zero-allocation gates (`IoBufferPoolAllocationTest`, fewest bytes of 8 rounds, `-ea`): a warm `acquireRaw` + `releaseRaw`
is 0 B on a private pool and on `BufferPool.io`, 64 runs out and back is 0 B, and the handle path costs exactly what
`LockFreeBufferPool`'s costs (the `PooledBuffer`).

Rejected: dropping the `idle` and `hits` atomics from the hot path (above): no measurable gain, and the idle count is what
enforces the 16 MiB cap.

## Running Benchmarks

### kotlinx-benchmark (JVM, JS, WasmJS, Native)

```bash
# All platforms
./gradlew benchmark

# Platform-specific
./gradlew jvmBenchmarkBenchmark
./gradlew jsBenchmarkBenchmark
./gradlew wasmJsBenchmarkBenchmark
./gradlew macosArm64BenchmarkBenchmark

# Quick validation (single iteration)
./gradlew quickBenchmark

# Subset (allocation only)
./gradlew subsetBenchmark

# Native-safe (excludes high-allocation benchmarks)
./gradlew nativeSafeBenchmark
```

### AndroidX Benchmark

```bash
# Requires connected device or emulator
./gradlew connectedBenchmarkAndroidTest

# Results output to:
# /sdcard/Android/media/com.ditchoom.buffer.test/additional_test_output/
```

## Text matrix

UTF-8 text changes are judged on `Utf8TextMatrixBenchmark` (all operations, contents, lengths, buffer kinds,
fresh and polluted JVM profile) and `Utf8TextMatrixTests`; see `scripts/text-matrix/` and the CLAUDE.md note.
`String.charAt` has one JVM-wide branch profile: after any code reads a UTF-16 string through it (locale
data does), C2 keeps its UTF-16 branch as a call in every per-char loop. The JVM text paths therefore copy
the text into a per-thread char window with `String.getChars` and loop over the array.

## Platform-Specific Recommendations

### JVM/Android
- **Use Direct buffers** for I/O operations - they avoid an extra copy
- **Heap buffers** are faster to allocate (7.6M vs 1.3M ops/s)
- Bulk operations are extremely fast (46-56M ops/s)

### JavaScript
- Heap and Direct allocation are equivalent (both use Uint8Array)
- **Primitive read/write is slow** (36-38K ops/s) - batch operations when possible
- Bulk operations are reasonably fast (10M ops/s)

### WasmJS
- **Fastest allocation** of any platform (21M+ ops/s)
- Primitive operations are ~3x faster than JS (111K vs 36K ops/s)
- Good choice for compute-heavy workloads
- Since Kotlin 2.4.20, prefer Direct (`BufferFactory.Default`) for bulk byte work: heap-backed
  `xorMask` and `contentEquals` roughly halved while the direct equivalents held or improved
  (see [Kotlin 2.4.20: heap/direct divergence](#kotlin-2420-heapdirect-divergence)). This pulls
  against reaching for `managed()` purely to sidestep linear-memory leaks in throughput-sensitive
  paths — pair Direct with `use { }` instead, which addresses the leak without the slowdown.

### Apple/Native (iOS, macOS, etc.)
- Zero-copy slicing via pointer arithmetic (17.6M ops/s)
- Direct memory operations via memcpy for bulk writes
- Pointer reinterpretation for fast primitive reads

## Optimizations Applied

### Apple/Native Platform
1. **Zero-copy slice**: `MutableDataBufferSlice` uses pointer arithmetic instead of `subdataWithRange()`
2. **memcpy bulk writes**: Direct memory copy instead of intermediate ByteArray
3. **Pointer reinterpretation**: `readShort/Int/Long()` use `CPointer.reinterpret<>()`
4. **Direct pointer reads**: `readByteArray()` avoids NSData allocation

These optimizations improved Native performance by 1.3-1.7x and fixed OOM crashes during high-frequency slice operations.

### SIMD-Accelerated Bulk Operations (Native)

On native platforms (Apple ARM64, Linux x86_64), Direct buffers (from `BufferFactory.Default`) use C cinterop functions that Clang auto-vectorizes to NEON or SSE2/AVX2 instructions.

**macOS ARM64 Benchmark Results (64KB buffers):**

Comparison uses the same Direct buffer type — "Baseline" is the old Kotlin-only implementation
(Long-based reads/writes via `getLong`/`set`) that was used before the SIMD overrides:

| Operation | SIMD | Baseline (Kotlin-only) | Speedup |
|-----------|------|------------------------|---------|
| xorMask | 635K ops/s | 4.3K ops/s | **146x** |
| contentEquals | 626K ops/s | 8.9K ops/s | **70x** |
| fill | 944K ops/s | 17.2K ops/s | **55x** |
| mismatch | 351K ops/s | 9.0K ops/s | **39x** |
| indexOf(Int) | 16.1M ops/s | 1.1M ops/s | **14x** |
| indexOf(Long) | 16.2M ops/s | 1.2M ops/s | **14x** |
| indexOf(Byte) | 42.4M ops/s | 3.9M ops/s | **11x** |
| indexOf(Int, aligned) | 36.9M ops/s | — | — |
| indexOf(Long, aligned) | 43.8M ops/s | — | — |
| bufferCopy | 939K ops/s | — | — |

**Key takeaways:**
- Use `BufferFactory.Default` (Direct) on native platforms for bulk operations (11-146x faster)
- `xorMask()` gains the most because SIMD avoids byte-order swapping overhead
- The `aligned` flag enables even faster SIMD scanning when data alignment is known
- `xorMask()` is critical for WebSocket per-message-deflate masking performance

**Running bulk benchmarks:**
```bash
./gradlew macosArm64BenchmarkBulkBenchmark
./gradlew jvmBenchmarkBulkBenchmark
./gradlew jsBenchmarkBulkBenchmark
```

### String Decoding (Apple Platforms)

The string decoding implementation uses platform-specific source sets to handle NSStringEncoding type differences across Apple platforms:

- **macOS, iOS, tvOS**: 64-bit platforms using `ULong` for NSStringEncoding
- **watchOS**: Mixed types (device uses `UInt`, simulators use `ULong`)

**Performance Impact**: Benchmark comparison shows **no regression** from string decoding changes:

| Platform | Benchmark | Before | After | Change |
|----------|-----------|--------|-------|--------|
| JVM | heapOperations | 149M ops/s | 162M ops/s | +9% |
| JS | heapOperations | 67M ops/s | 80M ops/s | +19% |
| WASM | linearBufferOps | 90M ops/s | 90M ops/s | ~0% |
| macOS | readWriteIntDirect | 99K ops/s | 238K ops/s | +140% |
| macOS | heapOperations | 14M ops/s | 31M ops/s | +117% |

The macOS improvements are from pointer-based optimizations in native code paths, not from string decoding changes (which are a separate code path used only for charset conversions).

### VarHandle vs Standard ByteBuffer (Android)

**Important Finding**: VarHandle is significantly SLOWER than standard ByteBuffer operations on Android's ART runtime.

| Operation | Standard ByteBuffer | VarHandle | Slowdown |
|-----------|---------------------|-----------|----------|
| Int R/W (Direct) | **6,658 ns** | 560,833 ns | **84x slower** |
| Long R/W (Direct) | **3,407 ns** | 279,619 ns | **82x slower** |
| Int R/W (Heap) | **8,086 ns** | 563,305 ns | **70x slower** |

*Tested on Realme RMX3933, Android 14 (API 34)*

**Why VarHandle is slower on Android:**
1. ART runtime hasn't optimized VarHandle operations like HotSpot JVM has
2. Polymorphic signature overhead causes boxing/unboxing
3. Standard `ByteBuffer.getInt()/putInt()` methods are already intrinsified

**Recommendation**: Use standard ByteBuffer methods for get/put operations on Android. MethodHandle for private field access (like `nativeAddress`) provides ~10x improvement over reflection, but requires minSdk 26+. This library currently uses cached reflection for `nativeAddress` to maintain minSdk 19 compatibility. MethodHandle optimization may be added in a future release with multi-version library support.
