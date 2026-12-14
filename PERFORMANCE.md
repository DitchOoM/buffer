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

`BufferPool.io` (native 64 KiB runs from 1 MiB slabs, four lock-free free stacks chosen by thread) against the
multi-threaded pool over `BufferFactory.Default` (`LockFreeBufferPool`, one stack per size class),
`PoolChurnBenchmark` and `RawPoolBenchmark` (`./gradlew :buffer:jmh`, JDK 21 FFM tier).

**Rig: alien (Linux, 24 cores, mostly idle), JVM pinned to 4 cores (`taskset -c 4-7`), `-f 3 -wi 3 -i 5 -prof gc`,
three rounds, the two sides interleaved and the order alternating per round.** Each cell is the median of the 45
iteration scores (3 rounds x 3 forks x 5) with the min and max in brackets, ops/s.

Four threads on one shared pool (`-t 4`):

| Benchmark | LockFree / Default | `BufferPool.io` | io / lock-free | B/op lf / io |
|---|---|---|---|---|
| `sameSizeHotLoop` | 3.69M (3.08-4.17) | 7.27M (6.78-9.04) | 1.97x | 0 / 0 |
| `mixedSizeChurn` | 1.37M (1.17-1.55) | 1.67M (1.56-2.03) | 1.22x | 344 / 344 |
| `interleavedChopAndLarge` | 0.87M (0.70-0.98) | 1.33M (1.26-1.75) | 1.53x | 367 / 344 |
| `RawPool.handle` | 3.07M (2.54-3.87) | 7.10M (6.50-9.82) | 2.32x | 32 / 32 |
| `RawPool.raw` | 4.28M (3.43-4.68) | 7.13M (6.72-9.48) | 1.67x | 0 / 0 |

One thread:

| Benchmark | LockFree / Default | `BufferPool.io` | io / lock-free | B/op lf / io |
|---|---|---|---|---|
| `sameSizeHotLoop` | 34.15M (33.4-34.9) | 36.62M (36.1-37.5) | 1.07x | 0 / 0 |
| `mixedSizeChurn` | 6.00M (5.70-6.10) | 5.90M (5.76-6.01) | 0.98x | 344 / 344 |
| `interleavedChopAndLarge` | 5.10M (4.70-5.18) | 5.38M (5.25-5.48) | 1.06x | 344 / 344 |
| `RawPool.handle` | 21.46M (20.3-21.9) | 22.36M (21.4-22.9) | 1.04x | 32 / 32 |
| `RawPool.raw` | 38.83M (37.0-39.8) | 44.61M (43.6-45.3) | 1.15x | 0 / 0 |

How the four-thread rows got here. The first version had **one** free stack. On the Mac Studio (loaded, 4 interleaved
rounds, `-f 1`) one thread was 1.01x to 1.33x faster than lock-free, but four threads on one pool measured 0.47x
(`mixedSizeChurn`, held in all four rounds), 0.69x (`sameSizeHotLoop`) and 0.83x (`interleavedChopAndLarge`). The
same shape reproduced on alien (`mixedSizeChurn` 0.75x). A JFR run of 4-thread `mixedSizeChurnIo` on alien put the
pool's own samples in `popRun`, the head `compareAndSet` and the head load: head contention on the one stack, where
lock-free spreads the same load over a stack per size class. The fix is the smallest that spreads it: four stripes,
each thread hashing to its own and stealing from the others when empty, with each stripe's head, idle count and hit
count 128 B apart; `trim` drains every stripe. Rejected on the way: taking the idle and hit counters off the hot path
(no measurable change on the one-stack version, so they were not the cause).

Zero-allocation gates (`IoBufferPoolAllocationTest`, fewest bytes of 8 rounds, `-ea`): a warm `acquireRaw` + `releaseRaw`
is 0 B on a private pool and on `BufferPool.io`, 64 runs out and back is 0 B, and the handle path costs exactly what
`LockFreeBufferPool`'s costs (the `PooledBuffer`).

## `ByteSegments`, held-value memory and the seal cost (B2, 2026-12-14)

alien, JDK 21 FFM tier, pinned with taskset, old and new interleaved, `-f 3 -wi 3 -i 5`, median ns/op (old/new, above 1.00x = new faster).
Old = the B1 base (`EncodeLinks`, 8 KiB links, `seal()`); new = `ByteSegments`, `BufferPool.io`, no `EncodeLinks`.

### EncodeGatherBenchmark

| bytes | encodeAndGather old / new | ratio | encodeOwnedAndGather old / new | ratio |
|---|---|---|---|---|
| 64 | 88.2 / 97.1 | 0.91x | 84.3 / 134.4 | 0.63x |
| 512 | 173.4 / 180.9 | 0.96x | 175.0 / 229.9 | 0.76x |
| 1 KiB | 263.9 / 267.0 | 0.99x | 271.8 / 283.6 | 0.96x |
| 4 KiB | 812.8 / 847.2 | 0.96x | 827.7 / 831.6 | 1.00x |
| 16 KiB | 3315 / 3075 | 1.08x | 3182 / 3112 | 1.02x |
| 64 KiB | 36150 / 13600 | 2.66x | 36230 / 13020 | 2.78x |
| 1 MiB | 345400 / 197000 | 1.75x | 353100 / 197000 | 1.79x |

B/op: encodeAndGather 344 -> 0 (64 B to 4 KiB), 568 -> 0 (16 KiB), 1913 -> 0 (64 KiB), 54864 -> 1 (1 MiB); encodeOwnedAndGather 0 -> 0, 24100 -> 1 at 1 MiB.

Not held (hold or improve): 64 KiB and above are 1.7x to 2.8x faster, 16 KiB is faster, 1 KiB to 4 KiB is within noise.
Not met: 64 B / 512 B `encodeAndGather` are 4 to 9 ns slower (segment table slot and link pops), and **`encodeOwnedAndGather` at 64 B / 512 B is 50 ns slower**: a held value of 4 KiB or less is copied once at seal into a small-class run, so it pins about its own size instead of a 64 KiB run. That cost is the price of the owner's memory bound; it is not free. Sizes the codec can state exactly start in the small run with no copy (`expectBytes`), but text sized only "at least" still pays the copy (measured 130 ns at 64 B with the hint, so the hint alone does not close it).

### ChainMqttBenchmark / ChainPrefixSendBenchmark (seal cost)

`ChainMqtt.chain` / `chainPrependedSegment` 47-51 -> 84-89 ns (0.56x): the benchmark now seals into a `ByteSegments` handle, reads its runs and closes it, where the old one read the chain's links in place. The 37 ns is one slot pop, one link pop per run and their pushes (stamped CAS on four free lists), 0 B/op. Unresolved: closing it needs a per-thread slot cache or a cheaper slot layout, left for B3/B4. `ChainMqtt.copy` / `exact` and `ChainPrefixSend` rows hold (0.86x-1.12x; the 20 B and 200 B `headroom` rows are 10-14% slower, the 2 KiB rows 8-12% faster).

### Retained memory: 10,000 held messages

| payload | 8 KiB links (old EncodeLinks) | io, no compaction | io, compact below 4 KiB (chosen) |
|---|---|---|---|
| 64 B | 8192 B each | 65536 B each | 256 B each |
| 512 B | 8192 B each | 65536 B each | 1024 B each |
| 4 KiB | 8192 B each | 65536 B each | 4096 B each |
| 16 KiB | 16384 B | 65536 B each | 65536 B each (above the threshold, not copied) |

Throughput of the mechanism alone (`ChainCompactBenchmark`, send-at-once / held-then-closed, ns/op):

| bytes | 8 KiB links | io, none | io, compact < 4 KiB | io, compact < 16 KiB |
|---|---|---|---|---|
| 64 | 70.7 / 76.7 | 73.3 / 80.8 | 94.5 / 106.6 | 93.5 / 104.6 |
| 512 | 74.0 / 83.3 | 75.4 / 81.3 | 108.5 / 126.1 | 101.5 / 111.1 |
| 4096 | 110.7 / 127.5 | 87.5 / 114.4 | 130.7 / 161.2 | 128.7 / 159.9 |
| 16384 | 253.5 / 504.4 | 143.8 / 404.2 | 142.3 / 408.9 | 316.8 / 521.4 |

Rejected, with numbers:
- 8 KiB links (`EncodeLinks`): bounds a held 64 B value at 8 KiB (32x its size) and is 1.7x to 2.8x slower at 64 KiB and above.
- `BufferPool.io` with no compaction: fastest small path but a held 64 B value pins a 64 KiB run (1000x); 10,000 messages hold 640 MiB.
- Compaction into heap buffers: 4 KiB went 103 -> 444 ns and allocated per value, which broke the 0-alloc gates.
- Compaction below 16 KiB: 16 KiB held rows 2.2x slower (316.8 vs 142.3 send-at-once) for a copy that saves 48 KiB; 4 KiB is the chosen threshold.

## Cheap `ByteSegments` handles, the floor, and the packed handle that was rejected (2026-12-14)

alien, JDK 21, pinned cores, `-f 3 -wi 3 -i 5 -prof gc`, rounds interleaved with the order rotated. Old = f09b3264 (B2).

**What changed.** A handle's links are parked on its slot when it closes (up to four, a plain array only the slot holder
touches), so the next value made from that slot takes them with no stack pop; a free slot goes to one of four per-stripe
cells (an exchange to take, a CAS to give) before the global stack. `SegTable` is a class (the library has one,
`SharedSegmentTable`); a model-checked test makes its own, because Lincheck rewinds plain fields but not atomics and a table
that outlives a run reached the next one half rewound. A use that a close from another thread overtook is refused with
`SegmentsGone` (the generation is read before and after the write; before, the write threw `BufferOverflowException` on a
returned buffer, which `EncodedOwnershipLincheckTest` caught: red on f09b3264, green on 95b8dc6f).

**The floor.** An MQTT QoS 0 PUBLISH, 64 B / 512 B payload, encoded into a run already in hand (no handle, no table, no seal):
38.9 / 42.8 ns, 0 B. A handle per message costs about 45 ns over that (3 locked operations are 16.5 ns of it, measured; the rest is
the slot and link bookkeeping). 100 messages appended into one chain and sealed once cost 34.8 / 37.7 ns per message
(`SmallFloorBenchmark.appendOnceExact`): one handle for a burst costs nothing per message. That is the small-message path:
exact-size messages appended into one chain, one seal per flush.

| per message, 64 B / 512 B | ns | B/op |
|---|---|---|
| floor: encode into a run in hand | 38.9 / 42.8 | 0 |
| 100 messages into one bare run | 39.4 / 42.3 | 0 |
| 100 exact-size messages, one chain, ONE seal | 34.8 / 37.7 | 0 |
| exact size, seal each | 84.0 / 92.7 | 0 |
| reserve + settle, seal each (a send today) | 91.4 / 96.4 | 0 |
| reserve + settle x100, one seal | 263 / 322 | 0 (a run per hole: not the shape to use) |

**A/B against f09b3264** (3 interleaved rounds, medians; new/old ns): ChainMqtt.chain 64 B 88.2/85.0 (1.04x), 512 B 91.3/88.7 (1.03x) and
chainPrependedSegment 88.4/90.5, 93.5/92.1: the handle cost is NOT reduced (the 3 locked operations are the floor; the goal of getting back to
B1's 47-51 ns was not met). ChainMqtt.copy / exact 0.94x-0.98x. EncodeGather.encodeAndGather 0.96x-0.99x, encodeOwnedAndGather 0.94x-1.02x
(64 B: 129.7 vs 138.3, the owned copy costs 36 ns over encodeAndGather's 93.8). ChainPrefixSend: headroom 0.74x-0.91x (faster),
prependedGathered 0.91x-1.09x, prependedTwoWrites 0.91x-1.16x and sizeFirst 1.08x-1.16x (slower at the large-body rows, wide ranges: the 2 KiB and 64 KiB
rows are dominated by copying and by outliers of one fork). 0 B/op unchanged on every 0 B row.

**Rejected: a packed single-run handle** (the run's link, offset and length in the handle's own bits, no slot). Link pop, a
generation CAS for stale-use detection and the link push are the same 3 locked operations, about 16.5 ns, so the best case is
41 (floor) + 9 (chain) + 16.5 = about 67 ns against about 84 now, at most 17 ns, and every table operation (`size`, `runView`,
`share`, `giveAway`, `close`, the run slices) would branch on a tag. The B1 47-51 ns had no stale-use detection at all. Not built.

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
