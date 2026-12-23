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

##### Kotlin 2.5.0 against 2.4.21 (JVM)

A compiler bump can move inlining, so the JVM benchmarks were run old against new: two builds of the same tree
(`integrate/7.0` at db5a6bbe on Kotlin 2.4.21, and the Kotlin 2.5.0 branch), JDK 25 (Zulu 25.0.4.1, FFM backend),
a Mac Studio with load averages of 8 to 13 from other jobs, **3 rounds interleaved old, new, old, new, old, new**.
Median of the three rounds per cell. JMH 2 forks, 3 x 1 s warm-up, 5 x 1 s measurement for the codec and pool rows;
the UTF-8 rows use the matrix benchmark's own settings with 1 fork per cell.

- Codec (`MqttBenchmark`, ASCII; CONNECT and PUBLISH_1K): decode, hand-written decode, kotlinx decode, the four encode paths.
- Pool churn (`PoolChurnBenchmark`): all 5 rows.
- UTF-8 (`Utf8TextMatrixBenchmark`): content ascii/cjk/emoji x chars 16/256/1024 x heap/native buffers x fresh profile,
  6 operations, 108 cells.

| Benchmark | Params | 2.4.21 | 2.5.0 | Unit | 2.5.0 vs 2.4.21 (>1 = faster) | Worst/best round spread |
|---|---|---|---|---|---|---|
| decodeGenerated | CONNECT | 105.4 | 103.0 | ns/op | 1.023x | 1.04x |
| decodeGenerated | PUBLISH_1K | 57.4 | 61.0 | ns/op | 0.940x | 1.28x |
| decodeHand | CONNECT | 94.4 | 98.9 | ns/op | 0.954x | 1.12x |
| decodeHand | PUBLISH_1K | 48.6 | 54.2 | ns/op | 0.897x | 1.22x |
| decodeKotlinx | CONNECT | 192.4 | 190.6 | ns/op | 1.009x | 1.03x |
| decodeKotlinx | PUBLISH_1K | 72.0 | 67.7 | ns/op | 1.064x | 1.03x |
| encodeGeneratedDefault | CONNECT | 533.8 | 494.4 | ns/op | 1.080x | 1.29x |
| encodeGeneratedDefault | PUBLISH_1K | 874.6 | 897.3 | ns/op | 0.975x | 1.22x |
| encodeGeneratedInto | CONNECT | 142.0 | 148.4 | ns/op | 0.957x | 1.07x |
| encodeGeneratedInto | PUBLISH_1K | 72.9 | 70.1 | ns/op | 1.040x | 1.06x |
| encodeGeneratedPooled | CONNECT | 213.7 | 214.3 | ns/op | 0.997x | 1.10x |
| encodeGeneratedPooled | PUBLISH_1K | 149.1 | 147.6 | ns/op | 1.010x | 1.04x |
| encodeHand | CONNECT | 130.9 | 130.9 | ns/op | 0.999x | 1.10x |
| encodeHand | PUBLISH_1K | 68.5 | 67.3 | ns/op | 1.018x | 1.07x |
| encodeKotlinx | CONNECT | 112.3 | 111.0 | ns/op | 1.012x | 1.17x |
| encodeKotlinx | PUBLISH_1K | 78.2 | 86.1 | ns/op | 0.907x | 1.28x |
| interleavedChopAndLargeMultiThreaded | - | 11612144 | 11486401 | ops/s | 0.989x | 1.08x |
| mixedSizeChurnMultiThreaded | - | 9571260 | 9579499 | ops/s | 1.001x | 1.07x |
| mixedSizeChurnSingleThreaded | - | 14370723 | 13910608 | ops/s | 0.968x | 1.08x |
| sameSizeHotLoopMultiThreaded | - | 90354770 | 93380475 | ops/s | 1.033x | 1.06x |
| sameSizeHotLoopSingleThreaded | - | 220732985 | 222669221 | ops/s | 1.009x | 1.04x |

UTF-8, 108 cells: geometric mean of 2.5.0 over 2.4.21 is 0.997x, median 1.002x, and by operation decodeLenient 1.000x,
encodeLenient 1.010x, encodeStrict 0.997x, encodeWriteString 0.990x, sizeLenient 1.015x, sizeStrict 0.970x. Codec rows:
geometric mean 0.991x. Pool rows: 1.000x.

Every row sits inside the round-to-round spread of its own side (the last column of the table is the larger of the old
and new best-to-worst round ratio) except one cell, which is a JIT fork artefact and not the compiler: `sizeStrict`,
native buffer, 16 ASCII chars, 5.7 ns on 2.4.21 against 8.8 ns on 2.5.0 in the first run. With 1 fork per cell the
cell is bimodal, a fork either compiles the 5.8 ns shape or a 9 ns one. Re-run with 16 forks per side, 8 on each of two
occasions: 2.4.21 forks 5.94 5.89 6.04 6.58 6.20 6.78 9.52 6.13 and 5.90 5.71 5.84 6.24 9.44 5.86 5.76 5.74; 2.5.0 forks
5.91 5.93 5.97 6.04 6.07 6.17 5.98 6.00 and 5.67 5.82 5.83 5.78 5.76 5.69 5.66 5.80. Both builds produce the 9 ns fork
now and then (2.4.21 twice in 16, 2.5.0 not in these 16), so there is no 2.5.0 slowdown there.

No row moves by more than its noise: Kotlin 2.5.0 does not change the JVM performance of the codec, pool or UTF-8
paths. (JS and Wasm benchmarks were not part of this A/B; their tests pass on 2.5.0.)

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

## Text decode and encode: old vs new

Old = `95b8dc6f` (integrate/7.0 before this change), new = this change. Old and new were interleaved round by round, 3 rounds,
median of the rounds, ops/s (higher is better). The old decoders were not exact (a dropped BOM, substituted ill-formed input,
windows-1252 for ISO-8859-1 / US-ASCII on JS), the new ones are exact against the conformance tables, so a row may differ for
that reason. Nothing is slower outside the rounds' own spread.

Apple and Linux: `./gradlew :buffer:<platform>BenchmarkConformanceBenchmark` (config `conformance`: 3 warm-ups, 5 iterations of
500 ms, JVM `String.charAt` profile polluted first; Mac Studio macosArm64, alien linuxX64). Rows: `len` = readText(Lenient),
`str` = readText(Strict), `strRead` = readText(length), `stream` = StreamingStringDecoder, `enc` = writeText; ASCII / Mixed /
Cjk / Emoji at 16 / 1024 / 65536 chars.

### Apple (macosArm64)

The Apple UTF-8 decode no longer goes through Foundation / CoreFoundation, which is not exact (it drops a BOM, substitutes some
ill-formed input) and needs a second pass to prove otherwise: a C pass in `simd.def` (`buf_utf8_decode_utf16`) decodes and
validates RFC 3629 in one go, ASCII runs eight bytes a step. Windows under 48 bytes keep Kotlin's strict decoder. `enc` is
unchanged code (noise).

| row | old ops/s | new ops/s | new/old |
|---|---:|---:|---:|
| encAscii16 | 6.75M | 6.89M | 1.02x |
| encAscii1k | 688.0k | 700.3k | 1.02x |
| encAscii64k | 12.0k | 12.2k | 1.02x |
| encCjk64k | 6.0k | 6.1k | 1.01x |
| encEmoji64k | 9.4k | 9.2k | 0.98x |
| encMixed16 | 6.61M | 6.81M | 1.03x |
| encMixed1k | 514.5k | 521.4k | 1.01x |
| encMixed64k | 8.6k | 8.4k | 0.98x |
| lenAscii16 | 3.61M | 14.49M | 4.02x |
| lenAscii1k | 1.31M | 3.45M | 2.64x |
| lenAscii64k | 24.9k | 71.0k | 2.86x |
| lenCjk16 | 3.19M | 8.71M | 2.73x |
| lenCjk1k | 360.7k | 733.6k | 2.03x |
| lenCjk64k | 6.5k | 11.5k | 1.77x |
| lenEmoji16 | 3.27M | 11.70M | 3.58x |
| lenEmoji1k | 521.3k | 1.22M | 2.34x |
| lenEmoji64k | 9.7k | 16.4k | 1.69x |
| lenMixed16 | 3.25M | 14.61M | 4.50x |
| lenMixed1k | 397.6k | 2.39M | 6.02x |
| lenMixed64k | 6.7k | 45.8k | 6.82x |
| strAscii16 | 3.52M | 15.03M | 4.27x |
| strAscii1k | 1.38M | 3.67M | 2.67x |
| strAscii64k | 27.7k | 68.2k | 2.46x |
| strCjk1k | 383.4k | 681.4k | 1.78x |
| strCjk64k | 6.6k | 11.4k | 1.72x |
| strEmoji1k | 532.2k | 1.22M | 2.30x |
| strMixed16 | 3.30M | 14.32M | 4.34x |
| strMixed1k | 399.4k | 2.19M | 5.48x |
| strMixed64k | 6.5k | 46.2k | 7.10x |
| strRead16 | 3.19M | 14.21M | 4.45x |
| strRead1k | 364.0k | 2.36M | 6.49x |
| strRead64k | 6.3k | 44.9k | 7.16x |
| streamAscii16 | 8.44M | 25.37M | 3.01x |
| streamAscii1k | 2.26M | 5.35M | 2.37x |
| streamAscii64k | 55.1k | 97.2k | 1.76x |
| streamCjk64k | 7.2k | 13.2k | 1.84x |
| streamEmoji64k | 10.2k | 20.7k | 2.02x |
| streamMixed16 | 6.52M | 25.03M | 3.84x |
| streamMixed1k | 449.2k | 2.75M | 6.13x |
| streamMixed64k | 7.3k | 48.2k | 6.63x |

### Linux x64

`writeText` / `writeText` of a string with an unpaired surrogate writes U+FFFD (simdutf's transcoder wrote nothing). Valid
UTF-16 stays on the one-pass simdutf path; only a string simdutf refuses is repaired first, so the `enc` rows are unchanged
(noise). The decode rows are unchanged code.

| row | old ops/s | new ops/s | new/old |
|---|---:|---:|---:|
| encAscii16 | 21.50M | 21.90M | 1.02x |
| encAscii1k | 930.9k | 953.4k | 1.02x |
| encAscii64k | 14.5k | 14.5k | 0.99x |
| encCjk64k | 5.2k | 5.3k | 1.02x |
| encEmoji64k | 9.6k | 9.7k | 1.00x |
| encMixed16 | 21.33M | 21.41M | 1.00x |
| encMixed1k | 810.4k | 804.2k | 0.99x |
| encMixed64k | 13.2k | 13.0k | 0.99x |
| lenAscii16 | 25.70M | 25.25M | 0.98x |
| lenAscii1k | 818.6k | 816.9k | 1.00x |
| lenAscii64k | 13.5k | 13.6k | 1.01x |
| lenCjk16 | 18.09M | 18.76M | 1.04x |
| lenCjk1k | 517.5k | 521.6k | 1.01x |
| lenCjk64k | 8.2k | 8.2k | 1.00x |
| lenEmoji16 | 19.17M | 18.89M | 0.98x |
| lenEmoji1k | 654.5k | 659.5k | 1.01x |
| lenEmoji64k | 10.7k | 10.6k | 0.99x |
| lenMixed16 | 23.81M | 23.91M | 1.00x |
| lenMixed1k | 620.4k | 629.7k | 1.01x |
| lenMixed64k | 8.8k | 9.4k | 1.07x |
| strAscii16 | 24.34M | 25.14M | 1.03x |
| strAscii1k | 794.5k | 856.3k | 1.08x |
| strAscii64k | 13.5k | 13.6k | 1.01x |
| strCjk1k | 514.6k | 525.5k | 1.02x |
| strCjk64k | 8.1k | 8.4k | 1.03x |
| strEmoji1k | 662.5k | 652.9k | 0.99x |
| strMixed16 | 23.63M | 24.65M | 1.04x |
| strMixed1k | 616.3k | 633.2k | 1.03x |
| strMixed64k | 8.9k | 9.1k | 1.02x |
| strRead16 | 27.94M | 28.74M | 1.03x |
| strRead1k | 630.7k | 628.5k | 1.00x |
| strRead64k | 8.8k | 9.0k | 1.02x |
| streamAscii16 | 10.32M | 11.28M | 1.09x |
| streamAscii1k | 7.43M | 7.80M | 1.05x |
| streamAscii64k | 217.8k | 217.5k | 1.00x |
| streamCjk64k | 22.8k | 22.7k | 1.00x |
| streamEmoji64k | 22.2k | 22.2k | 1.00x |
| streamMixed16 | 9.75M | 10.81M | 1.11x |
| streamMixed1k | 1.96M | 1.99M | 1.02x |
| streamMixed64k | 34.8k | 34.9k | 1.00x |

### JVM (JDK 25, Mac Studio)

`./gradlew :buffer:jvmBenchmarkConformanceBenchmark`, same rows as above, re-measured against the tree with the Android/ICU
streaming REPLACE fix (the substitution now always advances at least one byte; Android keeps ICU's own REPLACE). The JVM
decode paths changed only in streaming REPLACE bookkeeping, so the `stream` rows are the ones to read (all within
+-6%, the rounds' spread is 1-10%). Three rows read faster (lenEmoji64k, lenMixed16, strMixed64k) on code this change did not
touch; no row is slower. 3 interleaved rounds, medians.

| row | old ops/s | new ops/s | new/old |
|---|---:|---:|---:|
| encAscii16 | 100.13M | 101.98M | 1.02x |
| encAscii1k | 6.42M | 6.63M | 1.03x |
| encAscii64k | 101.5k | 105.1k | 1.03x |
| encCjk64k | 14.3k | 14.6k | 1.02x |
| encEmoji64k | 32.7k | 33.1k | 1.01x |
| encMixed16 | 81.27M | 83.22M | 1.02x |
| encMixed1k | 2.37M | 2.37M | 1.00x |
| encMixed64k | 36.4k | 37.0k | 1.02x |
| lenAscii16 | 91.96M | 93.56M | 1.02x |
| lenAscii1k | 5.96M | 6.06M | 1.02x |
| lenAscii64k | 98.6k | 100.6k | 1.02x |
| lenCjk16 | 33.07M | 33.67M | 1.02x |
| lenCjk1k | 872.1k | 888.8k | 1.02x |
| lenCjk64k | 13.0k | 13.3k | 1.02x |
| lenEmoji16 | 38.65M | 39.52M | 1.02x |
| lenEmoji1k | 1.20M | 1.26M | 1.05x |
| lenEmoji64k | 17.8k | 19.5k | 1.10x |
| lenMixed16 | 57.76M | 66.23M | 1.15x |
| lenMixed1k | 2.54M | 2.56M | 1.00x |
| lenMixed64k | 38.5k | 37.9k | 0.99x |
| strAscii16 | 86.80M | 87.39M | 1.01x |
| strAscii1k | 5.86M | 6.15M | 1.05x |
| strAscii64k | 95.5k | 100.8k | 1.06x |
| strCjk1k | 865.6k | 894.2k | 1.03x |
| strCjk64k | 13.1k | 13.5k | 1.03x |
| strEmoji1k | 1.23M | 1.28M | 1.04x |
| strMixed16 | 62.30M | 63.23M | 1.02x |
| strMixed1k | 2.58M | 2.71M | 1.05x |
| strMixed64k | 37.3k | 41.3k | 1.10x |
| strRead16 | 40.72M | 40.19M | 0.99x |
| strRead1k | 1.30M | 1.33M | 1.03x |
| strRead64k | 21.1k | 21.0k | 1.00x |
| streamAscii16 | 30.66M | 31.11M | 1.01x |
| streamAscii1k | 1.17M | 1.22M | 1.05x |
| streamAscii64k | 21.1k | 20.9k | 0.99x |
| streamCjk64k | 10.9k | 11.4k | 1.04x |
| streamEmoji64k | 13.7k | 14.5k | 1.06x |
| streamMixed16 | 28.87M | 30.70M | 1.06x |
| streamMixed1k | 1.30M | 1.35M | 1.04x |
| streamMixed64k | 21.1k | 21.6k | 1.02x |

### Kotlin/JS (Node)

Non-UTF-8 reads in `buffer-text` (`readText(length, charset)`; there is no benchmark module there, so a throwaway
`jsNodeTest` timing loop, 5 x 500 ms, median, 3 interleaved rounds, ASCII text). `latin1Read*` uses `Buffer.latin1Slice`
(exact, native; `TextDecoder("iso-8859-1")` is windows-1252). `asciiRead*` is the strict UTF-8 decode with a length check
(exact; `TextDecoder("ascii")` is windows-1252 and accepted bytes above 0x7F). Both reuse one cached decoder per encoding;
a `by lazy` decoder was 5x slower than a nullable field on a 16-byte read, so none is used.

| row | old ops/s | new ops/s | new/old |
|---|---:|---:|---:|
| latin1Read16 | 5.90M | 8.10M | 1.37x |
| latin1Read1k | 5.29M | 7.00M | 1.32x |
| latin1Read64k | 548.1k | 739.9k | 1.35x |
| asciiRead16 | 6.01M | 9.22M | 1.53x |
| asciiRead1k | 5.34M | 7.72M | 1.45x |
| asciiRead64k | 571.5k | 591.4k | 1.03x |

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

## `StreamProcessor.append(ByteSegments)` (B3, 2026-12-14)

`StreamParseChunksBenchmark` and `StreamParseSegmentsBenchmark` (`:buffer-codec-bench`): 16 frames of a 4-byte length and 100 body bytes appended, then parsed with `peekInt`, `skip` and `readBufferScoped`. alien (24 cores, shared with other runs), JDK 21, JMH `-f 3 -wi 3 -i 5 -prof gc`, pinned to cores 18-21, old and new interleaved in rounds (order swapped each round); the numbers are the median of the rounds.

Chunks appended as `ReadBuffer`s (the path that exists before and after B3), old = `a3c76e18`, new = `a07/stream-segments`:

| Frames | old ns/op | new ns/op | B/op old / new |
|---|---|---|---|
| inside one 4096-byte chunk (5 rounds) | 408 | 386 | 3360 / 3360 |
| straddling 48-byte chunks (5 rounds) | 787 | 786 | 0 / 0 |

Same bytes sealed into runs of a pool, appended as owned segments (new) against the old way, every run handed in as a `ReadBuffer` that holds its run (`appendRunsAsChunks`, the default body); the seal is in both sides (3 rounds):

| Frames | as chunks ns/op | owned segments ns/op | B/op chunks / segments |
|---|---|---|---|
| inside one 4096-byte run | 1188 | 1063 (-11%) | 3624 / 0 |
| straddling 48-byte runs | 5571 | 4361 (-22%) | 10320 / 0 |

The 3360 B/op of the chunk rows is the slice `readBufferScoped` makes of a partly read chunk; a run is read through the processor's own window, so the segments rows allocate nothing. A frame that straddles runs is copied once into a raw pool buffer (no handle); that path also dropped from 384 B/op to 0 for chunks.

## `StreamProcessor`: one ingress and transforms (B4, 2026-12-14)

`append(ReadBuffer)` is now the `SegmentSink.append(chunk)` extension over the one member `append(ByteSegments)`; the decompression wrapper is a `StreamTransform`. Same rig as B3: alien (24 cores, shared), JDK 21, JMH `-f 3 -wi 3 -i 5 -prof gc`, pinned to cores 18-21, old and new interleaved in 3 rounds (order swapped each round), median of the rounds. old = `a07/stream-segments` (96df71e6), new = `a07/stream-ingress`.

| Benchmark | old ns/op | new ns/op | B/op old / new |
|---|---|---|---|
| chunks, frames inside one 4096-byte chunk | 404 | 396 | 3360 / 3360 |
| chunks, frames straddling 48-byte chunks | 811 | 804 | 384 / 0 |
| owned segments, 4096-byte runs | 1054 | 1047 | 0 / 0 |
| owned segments, 48-byte runs | 4375 | 4392 | 0 / 0 |
| run-by-run chunks (the old default body, now a local helper), 4096 | 1260 | 1212 | 3624 / 3624 |
| run-by-run chunks, 48 | 5311 | 5703 (rounds overlap) | 10320 / 10320 |
| decompression (`StreamDecompressBenchmark`, 16 KiB raw deflate in 1024-byte chunks) | 32330 | 31497 | 36.3 / 36.2 |
| decompression, 256-byte chunks | 31723 | 33370 (rounds overlap) | 36.3 / 36.2 |

What it cost on the way, and the root:

- The first cut made every chunk a one-run handle all the way down (the chunk deque deleted). 4096-byte chunks were 14% faster and 0 B, but 48-byte chunks went 866 -> 3165 ns (3.7x): a handle per chunk is about nine atomic operations in the shared segment table (slot and link pop and push, the open counter, the state word), 70 ns a chunk on alien, and JFR put the time in `FreeList.get`, `SegmentTable.close` and `releasePassed`. Caching the head window cut it to 2670 ns (Studio), not enough.
- So the processor keeps its chunk deque for a chunk that arrives with no transform in front (`ChunkLane`, internal): the same bytes, no handle, B3's numbers. A class that wraps a processor, or a processor with a transform, is not a `ChunkLane`: the extension hands it the one-run `ByteSegments` (`byteSegmentsOfChunk`, 16 ns a chunk on an M-series Mac, 0 B once warm), so it sees every byte.
- The decompression stage built a lambda per append; when the JIT did not inline it away a fork showed 356 B/op against 36 (2 of 3 forks of the first run). It is made once now (`emit`), and all 12 forks read 36.2.

Zero-allocation gates (`StreamProcessorChunkAllocationTest`, fewest bytes of 8 rounds after warm-up settles, `-ea`): 50 appends of a wrapped 4096-byte chunk, of 48-byte chunks whose frames straddle, and through an observing transform are 0 B, and the `StreamProcessorSegmentsAllocationTest` gates from B3 are unchanged.

## Assembly of the 7.0.0-alpha05 candidate: the stack against `integrate/7.0` + Kotlin 2.5 (2026-12-14)

alien (24 cores, other projects' runners and agents on the box), JDK 21 FFM tier, `taskset` to four idle cores, JMH `-f 3 -wi 3 -i 5 -prof gc`,
**5 interleaved rounds, the order alternating per round**. Each cell is the median of the 75 iteration scores (5 rounds x 3 forks x 5) with
min and max in brackets; "per round" is the ratio of the two sides' per-round medians. old = `6b622e93` (`integrate/7.0` with Kotlin 2.5.0), new =
the assembled branch. The two sides run different benchmark code on purpose where the workload changed: the old `ChainMqtt` / `ChainPrefixSend` benchmarks read
the sealed chain's links in place, the new ones seal into a `ByteSegments` handle, read its runs and close it, which is what a sender now does.

| Row | old ns/op | new ns/op | new / old | per round | B/op old / new |
|---|---|---|---|---|---|
| `ChainPrefixSend.sizeFirst` 20 B | 314.9 (304.8-408.7) | 315.1 (307.0-374.6) | 1.00 | 1.00 0.96 1.00 0.94 1.03 | 216 / 216 |
| `sizeFirst` 200 B | 337.8 (324.1-399.2) | 337.3 (322.8-418.6) | 1.00 | 0.98 1.21 0.98 0.98 0.99 | 216 / 216 |
| `sizeFirst` 2 KiB | 883.3 (838.5-1123.6) | 860.2 (818.7-23316.9) | 0.97 | 0.98 0.98 1.00 1.27 0.98 | 216 / 216 |
| `sizeFirst` 64 KiB | 27344 (25617-45558) | 27122 (25327-39590) | 0.99 | 0.97 0.82 0.97 1.14 0.99 | 228 / 227 |
| `prependedTwoWrites` 20 B | 646.4 (622.0-768.4) | 696.0 (675.9-897.0) | 1.08 | 1.07 1.04 1.18 1.10 0.97 | 360 / 360 |
| `prependedTwoWrites` 200 B | 700.9 (665.6-812.3) | 792.1 (719.9-2363.0) | 1.13 | 1.25 1.02 1.13 1.12 1.01 | 360 / 360 |
| `prependedTwoWrites` 2 KiB / 64 KiB | 896.3 / 26664 | 895.3 / 26363 | 1.00 / 0.99 | | 360 / 371 |
| `prependedGathered` 20 B | 438.9 (408.6-538.8) | 473.7 (448.9-581.1) | 1.08 | 1.08 1.06 1.06 1.10 1.01 | 440 / 440 |
| `prependedGathered` 200 B | 453.4 (431.2-561.6) | 502.7 (475.4-595.6) | 1.11 | 1.20 1.12 1.10 1.11 1.17 | 440 / 440 |
| `prependedGathered` 2 KiB / 64 KiB | 865.1 / 26376 | 876.4 / 26709 | 1.01 / 1.01 | | 440 / 451 |
| `headroom` 20 B / 200 B | 329.2 / 350.8 | 398.8 / 424.1 | 1.21 / 1.21 | 1.15-1.37 / 1.10-1.44 | 144 / 144 |
| `ChainMqtt.copy` 64 B / 512 B | 69.6 / 73.2 | 69.9 / 73.1 | 1.00 / 1.00 | | 72 / 72 |
| `ChainMqtt.chain` 64 B | 46.0 (45.0-55.9) | 84.6 (82.4-86.9) | 1.84 | 1.84 1.84 1.85 1.57 1.84 | 0 / 0 |
| `ChainMqtt.chain` 512 B | 50.6 (48.0-59.8) | 88.2 (85.1-97.2) | 1.75 | 1.75 1.65 1.78 1.66 1.80 | 0 / 0 |

Verdicts. `sizeFirst` (every size) and `prependedTwoWrites` / `prependedGathered` at 2 KiB and 64 KiB hold within the spread. **The earlier 1.08-1.16x on
`sizeFirst` does not reproduce**: 0.97-1.00x here, and its spread covers 1.0 in every row. The small-body rows that do not hold are real, and the cause is the same in each:

- `prependedTwoWrites` / `prependedGathered` / `headroom` at 20 and 200 B (1.08-1.21x) and `ChainMqtt.chain` (1.75-1.84x, steady in every round) pay for the handle. The new benchmark
  seals into a `ByteSegments` handle and closes it, where the old one read the links of the chain it already owned. A handle is one slot pop and one link pop per run and their pushes
  (stamped CAS on the stripes' free lists); at 20-200 B that is 6-9% of a 300-700 ns send and 38 ns of a 46 ns encode. JFR shows where in the section below. The cost buys what the old
  design could not give: a sealed value that can be held, handed to another thread and closed there exactly once (`SegmentsGone`, `EncodedReleasedException`: the cross-thread race fixes),
  and a held value of 4 KiB or less costing its own size instead of a 64 KiB run (retained-memory table above). 2 KiB and larger bodies are within the spread because the copy and
  the write dominate.
- Not a regression and not called noise: `headroom` 2 KiB / 64 KiB (1.11 / 1.08) have a spread that reaches 31 us and 86 us (another tenant's burst on the box); their per-round ratios straddle 1.0 (1.17 1.37 0.85 0.78 1.67).

IoPoolClassesBenchmark, a pooled acquire + touch + release (`pre` = the tree before the size classes with the same benchmark added, `new` = assembled):

| size | pre ns/op | new ns/op | B/op pre / new |
|---|---|---|---|
| 2 KiB | 41.1 | 40.6 | 72 / 72 |
| 16 KiB | 41.0 | 40.9 | 72 / 72 |
| 64 KiB | 41.0 | 41.2 | 72 / 72 |
| **128 KiB** | **37,470** (29,185-42,481) | **41.1** (40.4-47.8) | **440 / 72** |

A read adapted past one 64 KiB run used to be a standalone native allocation freed after every read (37 us); it is a pooled 128 KiB run now (41 ns, 912x faster, 368 B/op less).
Memory of the small classes: a 2 KiB request is served from the 4 KiB class, never below the 2 KiB floor, so five 2 KiB connection buffers cost 20 KiB where the 64 KiB run
cost 320 KiB (`IoBufferPoolTests`: no run is born). 2 KiB, 16 KiB and 64 KiB acquire cost is unchanged (0.99-1.01x, spreads overlap).

`StreamParseSegmentsBenchmark.segmentsOwned` (mid = the stack before the single-ingress change, new = assembled): 4096-byte runs 1106.8 -> 1115.2 ns (1.008, per round 1.01 0.97 1.01 1.02 1.00),
48-byte runs 4436.7 -> 4444.8 (1.002); 0 B/op both. The 1.04x seen before is inside this spread. `runsAsChunks` 48-byte: 5184 -> 4867 (0.94, 5 of 5 rounds), 10528 -> 9376 B/op.

**Correction to the `runView` commit (`17f614f4`, "no cost measured on the 64 B rows").** That claim was wrong. The generation check `runView` now makes again before and after the write is two
volatile loads on the 64 B path, and the 64 B `ChainMqtt.chain` row is 1.04x slower with it (88.2 vs 85.0 ns), which is the price of refusing a use that a close from another thread
overtook with `SegmentsGone` instead of writing into a buffer that has gone back to the pool.

**Named cause of the handle cost (JFR, `ChainMqttBenchmark.chain` 64 B, 1 fork, 1831 execution samples, `-XX:+DebugNonSafepoints`).** `ChainedWriteBuffer.sealHandle` is 21.2% of
the samples inclusive; underneath it `FreeList.get` (the load of a stripe's stamped head in the slot / link pops) is the single hottest frame at 19.1% self, `SegTable.takeSlot` 4.6%,
the two compare-and-sets (`VarHandle...compareAndSet` 4.6%, `AtomicLong.compareAndSet` 3.9%) 8.5%, and `segmentsRunView` (the generation checks) 9.9% inclusive. That is the 38 ns:
two free-list pops, their pushes at close, and the checked view. It is a cost of the design (a handle that can be held and closed elsewhere), not a defect to fix; the 64 B / 512 B
`ChainMqtt.chain` rows are listed here as a cost, with the prepend and headroom 20 / 200 B rows, and 2 KiB and larger bodies absorb it.

## `PooledBuffer`: the reference count and the freed flag are one word in the handle (2026-12-14)

`PooledBuffer` (and `TrackedSlice`) held two `AtomicInt` objects, one for the reference count and one for the freed flag; socket's pool adoption data measured
`BufferPool.io.acquire` + free at 3.03 objects per operation on Kotlin/Native (linuxX64, 64 KiB), against 1.03 for `deterministic()` and 0.03 for `acquireRaw` / `releaseRaw`.
Both are now bits of one word in the handle itself (`PooledState`, an `expect` base class: a `@Volatile` int with an `AtomicIntegerFieldUpdater` on the JVM, `compareAndSetField`
on Kotlin/Native, a plain field on JS and Wasm). Bit 30 is FREED, bits 0-29 the count; `freeNativeMemory` claims FREED by CAS then drops the creating reference, a late `addRef` on a count of
zero is refused, an over-release is `check`ed, and the use-after-free guard reads the same word. Proof: `PooledBufferStateTests` (the old behaviours, plus a forced-interleaving red test
for each new transition: free vs `addRef`, free vs slice release, double free, over-release), the existing Lincheck models, and the K/N object count below.

| Kotlin/Native (macosArm64, GC-account sweep count) | before | after |
|---|---|---|
| objects per `BufferPool.io` acquire + free, single-threaded pool | 3.0069 | **1.0069** |
| the same, multi-threaded pool | 3.0069 | **1.0069** |

The remaining 1 is the handle itself (the 0.0069 is the amortised cost of the pooled storage). **Owner decision 12-14: no stdlib-internal API.** The first cut reached
`compareAndSetField` through `@file:Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")`; it is replaced. On Kotlin/Native a handle's state is now a slot in `StateSlab`, a growable
set of public `AtomicLongArray` words (generation in the high 32 bits, the refcount and freed flag in the low 32) with a stamped free stack of indices in `AtomicIntArray`s. The handle
holds its slot (index and generation) and is still one object. A handle used after its last reference dropped reads a different generation, which every user treats as freed with no
references, so the use-after-free guard survives the slot's reuse, and its stores and compare-and-sets fail instead of writing into the handle that got the index. Proof: `StateSlabTests`
(a forced stale handle against a reused index, growth past a chunk), `StateSlabLincheckTest` (two threads cycling alloc / cas / retire, model-checked with two-slot chunks so growth is
explored), and the existing `PooledBufferStateTests`, Lincheck models and `PooledBufferHeapCountTest`. The slab is commonMain code, so it is model-checked on the JVM.

| Kotlin/Native, macosArm64 debug binary, 5 rounds, ns per acquire + free of a 4 KiB pooled chunk | `compareAndSetField` | `StateSlab` |
|---|---|---|
| single-threaded pool | 857-909 | 860-909 |
| multi-threaded pool | 910-962 | 902-972 |
| single-threaded, with a slice taken and freed | 1808-1894 | 1814-1933 |
| objects per acquire + free (both pools) | 1.0069 | 1.0069 |

The slab costs one pop and one push of an index stack per handle, which is inside the spread of an acquire that also pops the chunk's own stack. Release-mode and Linux numbers were not taken.

JVM A/B (alien, 5 rounds, interleaved, `-prof gc`, `new` = before, `pb` = one word; throughput rows are ops/s so ratio < 1 means `pb` is slower, time rows the opposite):

| Row | new | pb | pb vs new | B/op new / pb |
|---|---|---|---|---|
| `IoPoolClassesBenchmark.acquireTouchRelease` 2 KiB / 16 KiB / 64 KiB / 128 KiB (ns) | 40.2 / 41.3 / 41.3 / 41.3 | 33.6 / 28.0 / 34.0 / 33.9 | 0.84 / 0.68 / 0.82 / 0.82 (faster) | 72 / 72 / 72 / 72 -> 32 / 0 / 32 / 32 |
| `PooledRefCountBenchmark.sliceAndRelease` single / multi | 36.4M / 30.3M | 38.3M / 28.4M | 1.05 / 0.94 | 256 / 251 -> 229 / 256 |
| `sliceReadAndRelease` single / multi | 46.7M / 29.5M | 44.9M / 30.0M | 0.96 / 1.02 | 224 / 240 -> 224 / 256 |
| `RawPoolBenchmark.handleSingleThreaded` / `handleMultiThreaded` / `handleIo` | 133.7M / 21.4M / 22.1M | 129.8M / 20.9M / 23.1M | 1.03 / 1.02 / 0.96 in ops/s (new over pb) | 0 / 32 / 32 both |
| `RawPoolBenchmark.rawMultiThreaded` / `rawIo` | 39.3M / 43.5M | 39.4M / 43.4M | 1.00 / 1.00 | 0 / 0 |
| `RawPoolBenchmark.rawSingleThreaded` | 136.7M | 117.4M | **0.86** (slower) | 0 / 0 |

The pooled acquire is 18-32% faster and allocates 40-72 B less per operation. The slice rows' spreads overlap 1.0 (per-round 0.89-1.21). `rawSingleThreaded` is the row to explain, because
the raw path never touches a `PooledBuffer`: 5 forks x 4 rounds with `-prof gc` give 116 M ops/s for `pb` in 19 of 20 forks and 133-137 M for the old tree in all 20; the same row with the
profiler off gives 135.7-137.4 M (`pb`) against 135.2-137.9 M (old), and a `-XX:+PrintInlining` fork prints the same inlining tree on both sides and 136.5 M on both. So the 14% is
a property of attaching `-prof gc` to this build (it compiles the benchmark loop in a slower mode), not of the code a user runs; the cause inside the profiler's interaction was not isolated.

## One text name: `readText` / `writeText` (2026-12-14)

`readString` / `writeString` are deleted; the survivors are `readText(length)` and `writeText(text)` and the policy forms. The first fold made the one-argument forms lenient; the owner decision of
12-14 made them **strict** (`Utf8.Strict`), so the tables below, measured against the lenient one-argument form, are the cost of the policy path and of the stable encoder; the strict default first added
one validating scan per write, which "The strict write is one pass" below removed. `writeText(text)` carries the stable guarantee (identical bytes on every platform, `utf8Size` exactly what it writes), not
`writeString`'s platform-encoder path.

Measured per platform, 3 interleaved rounds (old tree and new tree alternate within each round), `Utf8TextMatrixBenchmark` rows ascii / cjk / emoji at 16 / 256 / 1024 chars, `fresh` profile,
`taskset` to four cores on alien (JDK 21 FFM tier; "native" is the FFM buffer, "heap" the array buffer). Each cell is the median of 3 rounds x 2 forks x 5 iterations, ns per call.
`decodeReadString` was added to the benchmark in the old tree for the baseline only.

| content | chars | buffer | encode: writeString -> writeText (ns) | ratio | decode: readString -> readText (ns) | ratio |
|---|---|---|---|---|---|---|
| ascii | 16 | heap | 19.7 -> 14.4 | 0.73 | 31.1 -> 15.2 | 0.49 |
| ascii | 256 | heap | 55.4 -> 53.7 | 0.97 | 172.4 -> 76.2 | 0.44 |
| ascii | 1024 | heap | 188.3 -> 186.9 | 0.99 | 677.7 -> 240.8 | 0.36 |
| ascii | 16 | native | 16.7 -> 15.4 | 0.93 | 17.5 -> 16.8 | 0.96 |
| ascii | 256 | native | 81.2 -> 80.3 | 0.99 | 112.9 -> 100.6 | 0.89 |
| ascii | 1024 | native | 292.7 -> 276.0 | 0.94 | 419.2 -> 343.0 | 0.82 |
| cjk | 16 | heap | 28.3 -> 25.2 | 0.89 | 55.9 -> 32.7 | 0.58 |
| cjk | 256 | heap | 174.5 -> 176.6 | 1.01 | 458.2 -> 563.1 | 1.23 |
| cjk | 1024 | heap | 651.6 -> 666.0 | 1.02 | 1739.8 -> 2239.9 | 1.29 |
| cjk | 16 | native | 26.4 -> 28.0 | 1.06 | 34.0 -> 35.4 | 1.04 |
| cjk | 256 | native | 245.2 -> 241.6 | 0.99 | 363.9 -> 345.5 | 0.95 |
| cjk | 1024 | native | 922.2 -> 954.6 | 1.04 | 1375.5 -> 1369.5 | 1.00 |
| emoji | 16 | heap | 26.7 -> 22.9 | 0.86 | 51.8 -> 33.4 | 0.65 |
| emoji | 256 | heap | 149.8 -> 150.2 | 1.00 | 342.2 -> 290.1 | 0.85 |
| emoji | 1024 | heap | 560.2 -> 577.0 | 1.03 | 1341.5 -> 1139.4 | 0.85 |
| emoji | 16 | native | 23.3 -> 24.5 | 1.05 | 32.9 -> 30.7 | 0.93 |
| emoji | 256 | native | 180.6 -> 181.6 | 1.01 | 310.8 -> 263.6 | 0.85 |
| emoji | 1024 | native | 693.1 -> 672.9 | 0.97 | 1208.4 -> 1045.8 | 0.87 |

**JVM verdict.** Encode: `writeText(text)` is the same bytes at the same speed (0.86-1.06, every ratio inside the 5-10% fork spread; the 0.73 at 16 ascii heap is a 5 ns gain from the one-argument form skipping the
policy dispatch). It writes U+FFFD for an unpaired surrogate where `writeString` threw, so the old path's throw is gone by design and `Utf8.Strict` keeps it. Decode: `readText(length)` is 1.5-2.8x faster on ASCII (heap), 1.1-1.2x on emoji,
level on the FFM buffers (0.82-1.04; a first cut of the fold made FFM CJK 1.7x slower because the strict decode straight off the segment address was only on `readString`, so `readUtf8TextJvm`'s happy path takes it again through `decodeUtf8Native`),
and **1.23x / 1.29x slower for CJK at 256 / 1024 chars on heap buffers** (458 -> 563 ns, 1740 -> 2240 ns): the array loop that `readText` already used for `Utf8.Lenient` is slower than the JDK decoder
`readString` called when most bytes are 3-byte sequences. **Known, owner decision 12-14: ship it, fix it in the next alpha.** That regression is accepted and not fixed in this candidate: it is the loop the library's own lenient/strict reads have always used, a heap CJK read
at 1 KiB costs 0.5 us more, and the decode strategy (`Utf8DecodeStrategy`) is where a CJK-aware choice would go; it needs its own A/B.

**Apple (macosArm64, Kotlin/Native)**: the same bodies behind both names, so the only difference is the extra layer. The first fold put `writeText(text)` through `writeText(text, Utf8.Lenient)`
(+65 ns at 16 chars, 22%); the one-argument form now calls the substituting primitive directly. Direct member call (a lower bound on the old `writeString`, which also type-dispatched) against the new name, 3 rounds, ns:
ascii 16: 289-298 vs 312-317; ascii 1024: 1592-1684 vs 1631-1656; cjk 16: 317-328 vs 332-345; cjk 1024: 3237-3555 vs 3302-3601; emoji 1024: 2013-2251 vs 2107-2310; decode within 2-5% (ascii 16: 1915-1927 vs 1964-1978;
cjk 1024: 6573-6855 vs 6596-6784). That is one type dispatch (about 20 ns) at the smallest size and unchanged from 256 chars up.

**JS, Wasm, Linux**: not measured separately. `writeUtf8SubstitutingPlatform` on these ends in the same `writeUtf8String` body `writeString` called, and `readText(length)` goes through the same policy read the
`readText(length, Utf8.Lenient)` form already used; there is no second encoder to choose between, so no platform-encoder exception was needed anywhere: every platform's one-argument `writeText` writes the stable bytes.
The conformance suite (#463, `Utf8WriteParityTest`, lone surrogates anywhere) passes on JVM, macosArm64, JS Node and Wasm Node.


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


## Sealing a chain: flat table, link objects in the slot (alpha05)

Owner decision 12-14: attack the seal first. `sealHandle` was 21% of `ChainMqtt.chain` (the stamped free-list head read, `takeSlot`, two CAS). The seal now reaches its slot and links
through objects held by the slot (`beginSlot`, `linkObjs`, `addLink`) and a flat table read, not a stamped lookup per link. The use-after-close generation and the cross-thread close
are unchanged (Lincheck `ByteSegmentsLincheckTest`, `SegmentRunsLincheckTest`, `EncodedOwnershipLincheckTest`, `StateSlabLincheckTest` green).

alien, JDK 21 FFM tier, `taskset -c 8-11`, `-prof gc`, interleaved rounds (5 rounds), medians, ns per op (lower is better):

| row | before this change | after | ratio | per-round |
|---|---|---|---|---|
| `ChainMqtt.chain` payload=64 | 84.2 | 74.5 | 0.89 | 0.87 0.88 0.90 0.97 0.88 |
| `ChainMqtt.chain` payload=512 | 87.3 | 78.5 | 0.90 | 0.89 0.92 0.90 0.99 |
| `ChainCompact.heldThenClosed` 64 B | 75.7 | 72.7 | 0.96 | |
| `ChainCompact.sendAtOnce` 4096 B, compact | 136.6 | 122.2 | 0.89 | |
| `EncodeGather.encodeAndGather` 64 B | 92.5 | 87.6 | 0.95 | |
| `EncodeGather.encodeOwnedAndGather` 64 B | 131.7 | 122.3 | 0.93 | |
| `ChainPrefixSend` headroom / prepended / sizeFirst, 20 B to 64 KiB | | | 0.93 - 1.04 | noise |

B/op is unchanged on every row (0 for chain, 144/400/320/176 for the prefix rows). The noise on the long rows is the alien spread, not a change.

**Target missed, floor named.** The pre-ByteSegments base was 46.0 ns for the 64 B chain row; 1.2x of that is about 55 ns. The row is 74.5 ns, 1.62x. A second JFR after this change shows the
cost spread over the seal itself: `takeSlot` + `beginSlot` + `close` + the `AtomicIntegerArray` and `AtomicLong` compare-and-sets are about a third of the samples, with `stripeHint` /
`currentThreadHint` (a thread-id read) and `slotOf` behind them; the rest is the encode (`writeUtf8Substituting`, `encodeLatin1IntoCurrent`) and the drain. What is left is three atomic
operations per sealed chain (take the stripe's cached slot, publish the generation, close it) that the use-after-close guarantee needs; a per-thread slot that skips them would need either
a thread-owned slot table (a thread-local read costs about what the stripe hint does) or giving up cross-thread close safety, which the owner asked to keep. Not done in this candidate.

## The strict default (alpha05)

Owner decision 12-14: plain `writeText(text)` and `readText(length)` are strict on every platform; lenient is `Utf8.Lenient`, a policy argument. In a codec the policy comes from the codec context
(`TextPolicyKey`, default strict, `context.textPolicy()`).

alien, JDK 21, `taskset -c 8-11`, `Utf8TextMatrixBenchmark`, fresh profile, 2 forks, ns per op:

| content, chars | buffer | write lenient | write default (strict) | decode lenient | decode strict | validate only |
|---|---|---|---|---|---|---|
| ascii 16 | heap / native | 14.8 / 15.8 | 25.3 / 26.1 | 14.3 / 17.0 | 12.5 / 17.0 | 3.2 |
| ascii 256 | heap / native | 54.0 / 87.2 | 86.9 / 116.8 | 59.7 / 101.0 | 59.6 / 101.8 | 20.4 |
| ascii 1024 | heap / native | 178.2 / 294.4 | 276.2 / 389.7 | 194.3 / 329.8 | 192.3 / 337.4 | 84.2 |
| cjk 16 | heap / native | 24.4 / 28.9 | 38.7 / 39.8 | 32.4 / 35.9 | 32.6 / 35.8 | 33.6 |
| cjk 256 | heap / native | 176.0 / 250.0 | 255.1 / 330.3 | 565.0 / 342.6 | 559.2 / 343.8 | 416.2 |
| cjk 1024 | heap / native | 655.0 / 898.0 | 926.3 / 1213.8 | 2218.0 / 1355.5 | 2210.6 / 1366.9 | 1643.6 |

- **Decode:** strict costs nothing over lenient (equal within noise in every cell).
- **Write (superseded by the fused strict write below):** the first cut checked the text for unpaired surrogates before it encoded, 1.3x to 1.7x the lenient write (ascii 1024 heap: 178 to 276 ns).
  A protocol that knows its text is well formed and wants the old speed can still set `Utf8.Lenient` once through `TextPolicyKey`, but it no longer gains anything by it.
- **Validate only:** there is no public `Utf8.validate`. The internal `Utf8TextDecoder.firstMalformedOffset(bytes, offset, length)` checks a `ByteArray` and builds no String. It is 3x to 4x faster than a strict decode on ascii (84 against 192 ns at 1024 chars on heap) but slower than the strict decode on cjk (1644 against 1367 ns native, 416 against 343 ns at 256), so it is not a public API candidate in this form. A public check would have to work on a `ReadBuffer` window without a copy.

### The strict write is one pass (alpha05)

`writeText(text)` and `writeText(text, Utf8.Strict / Checked)` used to scan the whole text for an unpaired surrogate, then encode it. They now validate while they encode: the encoder that already
runs rejects where it meets a surrogate with no partner, and a rejected write leaves the position and limit as they were (bytes it stored past the position are not visible). Same bytes, same
`MalformedTextException.UnpairedSurrogate` and index on every platform; a text that overflows and also holds an unpaired surrogate still reports the surrogate. Where each platform does it:

| platform | the one pass |
|---|---|
| JVM heap, direct, FFM, `ByteBuffer` | the rejecting twin of the substituting encoder (`encodeUtf8RejectingToArray`, `encodeUtf8ToNative`, `encodeUtf8RejectingToByteBuffer`) throws where the surrogate is met |
| Linux | simdutf's transcode refuses it (returns 0) |
| Apple | Foundation's `dataUsingEncoding` returns null for it |
| JS, wasm, `ByteArrayBuffer`, wrappers | the substituting write, then one look at the text only when it was not all ASCII (an ASCII text writes exactly one byte a char, nothing else does) |

alien, JDK 21, `taskset -c 8-11`, `Utf8TextMatrixBenchmark` (`encodeLenient`, `encodeDefault`), polluted profile, `-prof gc`, 5 interleaved rounds (old, new alternating first), median ns per op, old = 5e5f15bd:

| content, chars | buffer | old lenient | old default | old ratio | new lenient | new default | new ratio | new default / old default |
|---|---|---|---|---|---|---|---|---|
| ascii 16 | heap / native | 14.4 / 15.7 | 25.0 / 26.3 | 1.73 / 1.67 | 14.4 / 15.3 | 14.6 / 16.0 | 1.01 / 1.04 | 0.58 / 0.61 |
| ascii 256 | heap / native | 57.4 / 79.5 | 86.1 / 112.8 | 1.50 / 1.42 | 55.8 / 81.9 | 53.4 / 79.5 | 0.96 / 0.97 | 0.62 / 0.70 |
| ascii 1024 | heap / native | 175.3 / 288.4 | 279.2 / 399.0 | 1.59 / 1.38 | 176.0 / 295.4 | 174.0 / 301.1 | 0.99 / 1.02 | 0.62 / 0.75 |
| cjk 16 | heap / native | 24.1 / 26.6 | 38.8 / 40.5 | 1.61 / 1.52 | 24.6 / 26.6 | 23.2 / 26.5 | 0.95 / 1.00 | 0.60 / 0.65 |
| cjk 256 | heap / native | 170.4 / 242.9 | 248.7 / 312.7 | 1.46 / 1.29 | 172.8 / 238.0 | 170.9 / 238.1 | 0.99 / 1.00 | 0.69 / 0.76 |
| cjk 1024 | heap / native | 662.2 / 912.5 | 910.3 / 1132.7 | 1.37 / 1.24 | 658.9 / 911.6 | 672.3 / 908.7 | 1.02 / 1.00 | 0.74 / 0.80 |
| emoji 16 | heap / native | 22.5 / 23.9 | 37.0 / 38.8 | 1.65 / 1.62 | 22.3 / 23.5 | 21.6 / 22.8 | 0.97 / 0.97 | 0.58 / 0.59 |
| emoji 256 | heap / native | 149.4 / 177.7 | 208.9 / 242.3 | 1.40 / 1.36 | 150.4 / 178.2 | 147.9 / 179.0 | 0.98 / 1.00 | 0.71 / 0.74 |
| emoji 1024 | heap / native | 558.3 / 669.9 | 775.2 / 968.3 | 1.39 / 1.45 | 554.0 / 660.0 | 557.0 / 678.7 | 1.01 / 1.03 | 0.72 / 0.70 |

Allocation is 0 B per op in every cell, old and new. The strict write is within 1.04x of the lenient write in every cell (the old one was 1.24x to 1.73x).

macosArm64 (Kotlin/Native debug test binary, in-process timing, Mac Studio, 5 interleaved invocations of 3 rounds, median ns per write), old = 5e5f15bd; ratio = strict / lenient:

| content, chars | old lenient | old strict | old ratio | new lenient | new strict | new ratio |
|---|---|---|---|---|---|---|
| ascii 16 | 333 | 567 | 1.70 | 330 | 346 | 1.05 |
| ascii 256 | 633 | 4716 | 7.45 | 650 | 657 | 1.01 |
| ascii 1024 | 1569 | 21080 | 13.44 | 1615 | 1648 | 1.02 |
| cjk 16 | 350 | 540 | 1.54 | 354 | 370 | 1.05 |
| cjk 256 | 1011 | 2965 | 2.93 | 984 | 1014 | 1.03 |
| cjk 1024 | 3031 | 11024 | 3.64 | 3061 | 3136 | 1.02 |
| emoji 16 | 335 | 532 | 1.59 | 335 | 349 | 1.04 |
| emoji 256 | 748 | 3322 | 4.44 | 725 | 754 | 1.04 |
| emoji 1024 | 2036 | 13668 | 6.71 | 2044 | 1997 | 0.98 |

The macOS native write ran the check as a per-character Kotlin loop (a debug binary makes that loop slow, so the old ratios overstate a release build); Foundation's own refusal replaces it. JS, wasm and Linux are
covered by the conformance tests (`StrictWriteOnePassTests`, `Utf8TextMatrixTests`), not measured here. `utf8Size()` / `Utf8.Strict.size` stay one scan that returns the size and the first index together
(`sizeStrict` equals `sizeLenient`); a codec that sizes then writes now pays that scan plus the one fused write, where it used to pay the scan twice.

## `StreamProcessor`: a piece is copied when it wastes memory (alpha06)

A piece that arrives while the processor holds something is kept as it is when it pins at most 4 x its own bytes, counting 64 bytes for the object that holds it, and is copied into a tail block (the io pool's 256 B to 16 KiB classes) and released otherwise. The first piece after the stream ran dry is always kept. What a piece pins is its buffer's capacity (a buffer that does not report one counts as 64 KiB; a plain slice reports only its own length, so it is judged by that). For segments it is each link's capacity divided by the handles holding the link, so slices of one run that are all held share what the run pins; a lone slice of a 64 KiB run is copied. Held capacity is at most 16 x held bytes + the first piece + two 16 KiB blocks, for every piece size and pool (tested at 1 to 9000 bytes, exact and in 64 KiB runs, and with 1-byte pieces alternating with 21 to 5000-byte ones). A peer sending one byte a piece held 67.8 MB for 1034 bytes before (1034 x 64 KiB); now about 67 KB.

Holding is faster than copying at every size measured (16 B: 18.6 ns against 30 ns a piece), so the floor is memory, not time: a piece below about 22 bytes costs an object (~64 B) for fewer bytes than that.

Rig: Mac Studio, 5 interleaved rounds with the order alternating, old = `integrate/7.0` @ 93846980, head = the first version of this change (every piece of at most 4096 bytes copied, 9025b66b), new = this rule. `source:message:piece` is one framed message appended in pieces and read whole (`StreamSmallPiecesBenchmark`, io pool): `exact` pieces are buffers of exactly their bytes, `pooled` pieces are 64 KiB io-pool runs taken and filled per message as a socket's reads are. JVM: JMH `-f 1 -wi 3 -i 5 -prof gc`, ns/op median (min-max) of the 5 per-round medians. macOS native: release `test.kexe`, ns/op median of 5 x 200 ms per round, median (min-max) of the 5 rounds.

JVM:

| source:message:piece | old | branch head | new | new/old | B/op old / head / new |
|---|---|---|---|---|---|
| `exact:64:64` | 8.6 (8.6-8.7) | 8.6 (8.5-8.7) | 8.6 (8.4-8.8) | 0.99 | 0 / 0 / 0 |
| `exact:1024:1024` | 14.8 (12.7-15.2) | 13.1 (9.4-13.9) | 9.3 (8.9-9.6) | 0.63 | 16 / 16 / 16 |
| `exact:65536:65536` | 15.0 (12.0-15.5) | 9.9 (8.8-11.8) | 9.1 (8.9-9.9) | 0.61 | 16 / 16 / 16 |
| `exact:131072:65536` | 1743.4 (1731.7-2901.6) | 1753.3 (1703.2-2116.9) | 1737.3 (1706.4-1746.9) | 1.00 | 16 / 16 / 16 |
| `exact:4096:1` | 63921.7 (61287.6-65019.3) | 108212.9 (67104.5-111283.7) | 113304.9 (110859.5-117012.5) | 1.77 | 16 / 113 / 145 |
| `exact:4096:16` | 4885.6 (4725.0-4915.0) | 7542.8 (7370.8-7571.7) | 7847.4 (7794.4-7940.7) | 1.61 | 16 / 112 / 144 |
| `exact:4096:32` | 2410.7 (2340.6-2419.5) | 3939.5 (3829.2-4189.0) | 2397.6 (2356.6-2417.9) | 0.99 | 16 / 112 / 16 |
| `exact:4096:64` | 1235.3 (1220.5-1250.4) | 2089.6 (2073.4-2169.6) | 1250.0 (1229.0-1293.9) | 1.01 | 16 / 112 / 16 |
| `exact:4096:512` | 211.5 (209.6-214.0) | 416.8 (401.3-422.1) | 212.8 (204.2-214.5) | 1.01 | 16 / 80 / 16 |
| `exact:4096:1200` | 131.7 (130.0-137.6) | 240.6 (232.7-251.3) | 131.3 (128.8-132.8) | 1.00 | 16 / 48 / 16 |
| `exact:4096:1400` | 110.4 (109.7-112.8) | 218.4 (216.3-237.1) | 110.5 (106.9-112.0) | 1.00 | 16 / 48 / 16 |
| `exact:4096:4096` | 13.8 (12.8-14.9) | 12.1 (9.1-14.6) | 9.2 (8.8-10.5) | 0.66 | 16 / 16 / 16 |
| `exact:8192:4096` | 159.9 (158.2-165.7) | 278.0 (258.1-284.8) | 160.7 (157.3-525.2) | 1.00 | 16 / 48 / 16 |
| `pooled:64:64` | 33.8 (33.3-35.2) | 35.5 (35.0-40.8) | 34.5 (33.4-36.1) | 1.02 | 32 / 32 / 32 |
| `pooled:4096:1` | 13114088.7 (6706835.5-16183572.8) | 204910.9 (203170.8-213584.7) | 220472.2 (209696.0-231700.1) | 0.02 | 2110698 / 131185 / 131218 |
| `pooled:4096:16` | 12702.1 (12588.4-15167.7) | 13316.1 (13113.9-14025.6) | 13638.7 (13218.3-13921.9) | 1.07 | 8208 / 8304 / 8336 |
| `pooled:4096:512` | 484.9 (467.9-509.0) | 659.3 (651.8-708.5) | 669.6 (664.1-675.2) | 1.38 | 272 / 336 / 368 |
| `pooled:4096:1200` | 273.8 (266.1-280.8) | 378.7 (372.4-393.4) | 380.8 (366.5-388.1) | 1.39 | 144 / 176 / 176 |
| `pooled:4096:1400` | 227.0 (225.5-235.9) | 325.2 (316.6-335.3) | 322.5 (315.2-326.1) | 1.42 | 112 / 144 / 144 |
| `pooled:4096:4096` | 86.1 (78.4-108.0) | 97.8 (87.9-115.8) | 80.6 (78.4-92.7) | 0.94 | 48 / 48 / 48 |

macOS native (release):

| source:message:piece | old | branch head | new | new/old |
|---|---|---|---|---|
| `exact:64:64` | 84.5 (84.1-89.6) | 86.1 (81.3-88.0) | 83.7 (82.8-90.2) | 0.99 |
| `exact:1024:1024` | 89.5 (88.6-106.2) | 90.1 (85.6-91.1) | 87.7 (86.9-90.9) | 0.98 |
| `exact:65536:65536` | 89.8 (88.7-105.7) | 87.6 (86.2-91.2) | 88.4 (87.4-93.7) | 0.98 |
| `exact:131072:65536` | 1611.0 (1596.5-1679.3) | 1638.1 (1619.5-1685.2) | 1620.1 (1605.6-1629.8) | 1.01 |
| `exact:4096:1` | 212011.9 (208845.7-227476.7) | 333452.8 (331139.4-338205.9) | 338862.4 (337887.7-339830.2) | 1.60 |
| `exact:4096:16` | 13333.2 (13164.7-13487.0) | 21554.0 (21320.7-23716.6) | 21917.5 (21861.8-22007.5) | 1.64 |
| `exact:4096:32` | 6740.4 (6685.7-6803.5) | 11157.0 (11081.9-11339.6) | 6548.0 (6510.4-6694.7) | 0.97 |
| `exact:4096:64` | 3466.9 (3436.7-3490.4) | 5849.4 (5760.3-5965.2) | 3349.6 (3340.2-3525.9) | 0.97 |
| `exact:4096:512` | 557.0 (553.7-565.3) | 1098.2 (1074.2-1141.2) | 545.3 (543.9-580.6) | 0.98 |
| `exact:4096:1200` | 342.0 (338.7-364.3) | 593.4 (585.2-632.9) | 335.6 (333.7-347.1) | 0.98 |
| `exact:4096:1400` | 286.9 (283.7-305.8) | 508.9 (506.3-607.7) | 282.6 (279.1-291.2) | 0.98 |
| `exact:4096:4096` | 90.7 (88.8-95.1) | 88.3 (87.3-90.7) | 88.3 (86.9-93.9) | 0.97 |
| `exact:8192:4096` | 331.5 (311.8-382.6) | 516.8 (511.0-562.6) | 313.2 (302.6-498.6) | 0.94 |
| `pooled:64:64` | 213.1 (209.6-233.4) | 208.2 (207.8-210.3) | 212.8 (210.2-223.5) | 1.00 |
| `pooled:4096:1` | 3009333.3 (2875059.5-5682931.7) | 881155.3 (878576.2-888989.6) | 900023.9 (880153.9-915421.8) | 0.30 |
| `pooled:4096:16` | 49391.5 (48608.3-54115.9) | 55904.6 (55451.7-56109.6) | 56906.3 (55853.4-58247.2) | 1.15 |
| `pooled:4096:512` | 1913.4 (1884.2-1962.2) | 2251.1 (2241.2-2281.1) | 2439.0 (2396.0-2506.0) | 1.27 |
| `pooled:4096:1200` | 1036.7 (1028.5-1082.6) | 1219.6 (1214.5-1238.4) | 1240.6 (1210.1-1247.2) | 1.20 |
| `pooled:4096:1400` | 798.5 (777.7-842.8) | 994.6 (990.9-1130.1) | 1017.6 (992.7-1018.2) | 1.27 |
| `pooled:4096:4096` | 312.6 (295.8-351.4) | 298.6 (290.6-317.4) | 293.8 (263.1-328.8) | 0.94 |

The whole-message rows and the exact-capacity 32 to 4096-byte rows (512, 1200, 1400, 4096) are within the spread of old on both platforms (the head version doubled the 512 to 1400-byte rows). What is slower, and why: a piece that wastes memory is copied, so 1 and 16-byte pieces cost 1.6x (about 12 ns a piece plus about 100 ns a block), and pooled pieces of 512 to 1400 bytes, each pinning a 64 KiB run, cost 1.2x to 1.4x (one copy of at most 1400 bytes), which is what keeps a held stream of them at about 2x its bytes instead of 64 KiB a piece. The pooled 1-byte row is far faster than old because old holds a 64 KiB run per byte and exhausts the pool (4096 runs a message).
Rejected: copying every small append (the head version: doubled every 512 to 1400-byte row for no memory gain); a separate size floor (holding is faster than copying at every size, so the object's cost belongs in the pinned total); keeping a consumed block as a spare (a slice handed out of it may still read it); a plain buffer for a tail block on a pool whose acquire is oversized (a slice of it dies with the block on wasm).

## Scans on the JVM: the use-after-free check no longer slows every kind of buffer

**Found with** the 1BRC solver (`buffer-1brc`): on JDK 21 and 25 it read a mapped file in 0.5 to 0.6 s and the same bytes in buffers of `BufferFactory.Default` in up to 1.5 times that, one thread up to 1.8 times. The copy into those buffers is not it: 100 million rows (1.3 GB) take 22 to 31 ms on 8 threads into reused 1 MiB buffers, 55 to 61 ms into fresh memory, page faults included. The memory is not it either: the same bytes in deterministic buffers were as fast as the mapping.

**Cause.** Every data operation of every JVM buffer asks `BaseJvmBuffer.checkAlive()`. For a deterministic buffer it called `checkFreeable()`, 63 bytes of bytecode. C2 inlines a method above 35 bytes only where it is hot. In a program that reads mostly ordinary buffers and now and then a deterministic one (the solver keeps its station names in one) it was not, so C2 left a call in the shared scans ("too big" in its log), and with a call in a loop nothing is hoisted out of it: limit, session and check are loaded for every byte, for the ordinary buffers too. Two proofs: forcing that one method inline (`-XX:CompileCommand=inline`) takes the solver from 881 to 522 ms with no other change, and so does a process without any deterministic buffer (516 ms).

**Now** the check is a reference compare and one field read, and the only call sits behind the flag that a freed buffer sets. What it checks and throws is unchanged. `AliveCheckShapeTest` holds the shape in the class file, without a clock.

Solver, `Default` buffers already filled, ms, median [least..most] of 5 JVMs, interleaved (x86-64 Linux desktop, shared with other work):

| | JDK 17 | JDK 21 | JDK 25 |
|---|---|---|---|
| `Default`, 1 thread, 15 M rows, before | 552 [541..566] | 877 [871..894] | 885 [878..928] |
| after | 521 [504..528] | 542 [533..555] | 531 [520..543] |
| mapping, before | 536 [522..546] | 610 [488..768] | 598 [473..758] |
| after | 523 [496..529] | 507 [491..531] | 517 [468..522] |
| deterministic, before | 556 [547..570] | 518 [508..562] | 526 [524..590] |
| after | 541 [535..548] | 533 [512..554] | 543 [506..564] |
| heap, before | 594 [583..602] | 687 [676..710] | 722 [711..740] |
| after | 602 [584..603] | 619 [588..634] | 609 [596..629] |
| `Default`, 8 threads, 100 M rows, before | 497 [475..509] | 582 [463..887] | 638 [448..904] |
| after | 525 [511..530] | 460 [441..637] | 467 [455..502] |

`ScanInCompanyBenchmark`, 4 KiB, ns, median of 5 forks, interleaved, same machine; `alone` still has one deterministic buffer in the process, filled once:

| `Default` buffers, `alone` | JDK 17 before / after | JDK 21 | JDK 25 |
|---|---|---|---|
| `get(index)`, each byte | 862 / 874 | 4201 / 255 | 4143 / 257 |
| `getLong(index)`, each 8 bytes | 268 / 278 | 657 / 187 | 622 / 183 |
| `indexOf`, nothing found | 449 / 425 | 4537 / 372 | 4544 / 377 |
| `indexOf`, 16-byte lines | 1720 / 1480 | 4881 / 1042 | 4892 / 1014 |
| line, hash, compare with a deterministic key | 3543 / 3005 | 11185 / 2740 | 9598 / 2737 |
| `write(buffer)` | 58 / 57 | 45 / 31 | 28 / 46 |

The copy has two speeds, about 25 and about 45 ns, and both occur before and after. Heap buffers gain on `get` (3190 to 256 ns on JDK 21, 3144 to 249 on 25); deterministic and pooled ones stay within their spread. No operation allocates more than before (`getLong` in a `mixed` loop shows 48 B a call before and after).

**Slower, and left:** `indexOf` over 4 KiB without a match, on JDK 17 only, in a process that mixes buffer kinds: 11 to 19 % in three runs, direct and deterministic (660 to 733 ns). The slow `hashRange` this change first brought is gone, see "Word loops" below.

**Rejected:** the old check cut to 35 bytes (helps the solver as much, but C2 still leaves the call where it is rare: the `alone` rows above stayed at 3.6 to 9.5 us on JDK 21 and 25, and `indexOf` on JDK 17 became 6 times slower); one flag read for every buffer with no compare (as fast on one thread, but the flag of the object that all ordinary buffers share lies beside whatever the collector puts there: heap scans on 8 threads took 1.0 to 1.7 s instead of 0.6 in 13 of 35 JVMs, in 0 of 10 with objects 128 bytes apart, and in 0 of 15 with the compare); taking the `ByteBuffer` once before the loops of `indexOf` and `fill` (no difference left to gain).

**Not measured:** Android, ARM servers. The same benchmarks on an Apple M-series Mac, which was busy, agree on the large differences (`Default` on JDK 21 and 25: `get` 5 times, `indexOf` 10 times, line lookup 6 times faster) and are too noisy for the small ones.

## Pooled buffers: the use-after-release check reads a plain field

**Found with** `ScanInCompanyBenchmark`: a byte loop over 4 KiB of a buffer from `BufferPool.io` took 7.8 us on JDK 21 and 25 where the same loop over `BufferFactory.Default` takes 0.25. Network memory is pooled, and decoders read headers, lengths and varints from it one by one.

**Cause.** Not a call: C2's log shows everything inlined. `PooledBuffer.checkNotFreed` and `TrackedSlice.checkNotReleased` read the word that also holds the reference count, a volatile field. After a volatile read the compiler has to load again whatever it held from the byte before: the buffer behind the wrapper, its memory, its limit, its session. With a plain field in its place and nothing else changed the loop takes 0.25 us. An opaque read (`VarHandle.getOpaque`) in its place does not help (8.8 us). `LoopView`, which lends a loop callback its bytes, had the same read in front of every operation.

**Now** each handle has a plain flag for the check, written before the count is touched, by every caller of a release and not only by the one that wins it. The counting is unchanged and atomic where it was. A use that comes after the release, on the thread that released or on one that learned of it, gets the same exception as before. A use that races a release on another thread, with nothing between them, is a bug in the calling code; strict mode (`StrictBorrows`) catches it. Deterministic buffers have had this contract, for the same reason.

4 KiB, ns, before / after, median of 4 forks each, interleaved (x86-64 Linux desktop, shared with other work):

| | JDK 17 | JDK 21 | JDK 25 |
|---|---|---|---|
| pooled, `get(index)`, each byte | 5067 / 830 | 7880 / 250 | 7805 / 244 |
| pooled, `getLong(index)`, each 8 bytes | 729 / 123 | 939 / 30 | 902 / 26 |
| pooled, 64 frames: 4 `readByte()` and a `readInto` of 60 | 609 / 304 | 852 / 211 | 797 / 204 |
| pooled, `indexOf`, nothing found | 682 / 430 | 392 / 383 | 408 / 382 |
| pooled, `indexOf`, 16-byte lines | 2224 / 1379 | 1677 / 998 | 1655 / 995 |
| pooled, `write(buffer)` | 87 / 87 | 32 / 31 | 30 / 29 |
| `LoopView` on a pooled buffer, each byte | 7149 / 825 | 9751 / 249 | 10011 / 244 |
| `LoopView`, 64 frames | 807 / 344 | 1030 / 213 | 1036 / 211 |
| pooled, each byte, `mixed` | 5607 / 833 | 7894 / 1072 | 7910 / 1069 |
| pooled, 64 frames, `mixed` | 625 / 417 | 1005 / 483 | 969 / 772 |

`mixed`: the process has run every operation over heap, `Default`, pooled and deterministic buffers first. There `getLong` over a pooled buffer has two speeds on JDK 21 and 25, 26 to 32 ns and 1200 to 1300 (before: 820 to 1280 always). With C1 only (`-XX:TieredStopAtLevel=1`) every row is within a few percent of before. Nothing allocates more.

**Not gained:** a loop that itself sees three or more classes of buffer at its call pays for the call, 2 to 2.5 ns, whatever the buffer does: 4 KiB byte by byte takes 6.6 to 9.8 us for every kind there, before and after. Read a header into an `Int` or `Long` where that matters.

**A slice of a pooled buffer** also reads a plain flag of its chunk, since `BufferPool.release()` refuses the slices too. In a process that only reads slices nothing changes (every row within 3 % on JDK 17, 21 and 25). In a `mixed` one, 64 frames over a slice go from about 300 to about 400 ns on JDK 21 and 25 and `hashRange` takes 8 to 10 % longer; over the pooled buffer itself nothing changes. Nothing is allocated. **Rejected:** the throw moved out of the check and the flag read without its getter, which gains nothing (448 ns).

**Held by** `NoVolatileReadPerByteTest` (class files of every buffer kind: no operation on a few bytes reaches a volatile field or an atomic outside strict mode) and `UseAfterOwnReleaseLincheckTest` (a thread that released a handle is refused afterwards, in every order of two releases).

## Word loops: `while (i < words)`, not `while (i + 8 <= length)`

**Found with** `hashRange`, which had two speeds, about 450 and about 1100 ns for 4 KiB, chosen anew in each process. The machine code of the two differs in one thing: in the slow one a value that belongs to the caller travels from a general register to a vector register and back in every turn, about 11 cycles, longer than the hash step itself. C2 does that where it has a loop with a safepoint in it, and it kept one because it did not take the loop for a counted loop: the condition compared `i + 8`, not `i`. For the same reason it neither unrolled the loop nor moved the checks of `getLong` out of it.

**Now** the bound is worked out before the loop (`wholeWords`), in `hashRange`, `hashCode`, `regionEquals`, `contentEquals`, `mismatch`, `indexOf` and the XOR mask. 4 KiB, ns, before / after, median of 8 forks for `hashRange` and 4 for `regionEquals`:

| | JDK 17 | JDK 21 | JDK 25 |
|---|---|---|---|
| `hashRange`, `Default` | 432 / 379 | 1057 / 381 | 1080 / 384 |
| `hashRange`, heap | 998 / 390 | 1000 / 377 | 1015 / 379 |
| `hashRange`, deterministic | 1093 / 376 | 1015 / 377 | 1036 / 380 |
| `hashRange`, pooled (4 forks) | 1163 / 398 | 1054 / 408 | 1066 / 430 |
| `regionEquals`, `Default` | 239 / 129 | 273 / 135 | 269 / 135 |
| `regionEquals`, pooled | 370 / 141 | 1013 / 135 | 1007 / 140 |

Over all kinds, JDKs and forks `hashRange` now takes 366 to 499 ns, before 401 to 1162. In a `mixed` process the gain is 5 to 30 %. `indexOf` and `hashCode` do not change.

**Held by** `WordLoopShapeTest`, which finds the old form in the class files of the module. The UTF-8 loops are left out: they are judged on the text matrix. A caller's own `for (i in 0 until n step 8)` has the same two speeds on JDK 17; `while (i < n)` does not.

**On Android neither change shows.** Release build, `speed-profile`, two alternating builds on one arm64 phone, ns for 4 KiB, before / after, median of 12 runs each:

| | pooled | `LoopView` on a pooled buffer | `Default` |
|---|---|---|---|
| each byte | 58065 / 57998 | 73909 / 74467 | 41232 / 40754 |
| `getLong`, each 8 bytes | 7056 / 7109 | 9119 / 9139 | 5123 / 5109 |
| 64 frames | 5344 / 5307 | 6641 / 6679 | 3348 / 3339 |
| `hashRange` | 7868 / 7931 | 9685 / 9765 | 5888 / 5933 |
| `regionEquals` | 15093 / 15206 | 17016 / 17145 | 11344 / 11336 |
| `indexOf`, nothing found | 29568 / 29455 | 29320 / 29121 | 6062 / 6004 |

ART calls the buffer through its interface for each byte (10 to 18 ns) and does not hoist or unroll there, so a volatile read in the check was never what a byte cost. The first series ran the old build first in each pair and showed the new one 5 % slower on every row; with the order alternating the difference is gone. `indexOf` over pooled memory is five times slower than over `Default` there, before and after: see "Pooled memory on Android" below.

**Not measured:** ARM desktops, Kotlin/Native, JS (the loops are shared code).

## Pooled memory on Android: one check in a base class, and `indexOf` and `fill` by words

**Cause.** `indexOf(byte)` and `fill` over memory from `BufferPool.io` called the buffer once for each byte. `BaseJvmBuffer` now takes its `ByteBuffer` once and reads or writes whole words. The check of a pooled handle is a final function of `CheckedReadBuffer` that compares two plain fields, which ART puts in line. The first form of that base asked an overridden function instead: 65 us for the byte row below.

Release build, compiled ahead (`speed`), one arm64 phone, Android API 37, 6 alternating rounds, ns for 4 KiB unless it says otherwise, before / after:

| | pooled | `Default` |
|---|---|---|
| `indexOf`, nothing found | 27582 / 2618 | 5955 / 2558 |
| `fill` | 20028 / 4635 | |
| each byte | 55208 / 45542 | no change |
| `getLong`, each 8 bytes | 6984 / 5712 | no change |
| `hashRange` | 7904 / 6848 | no change |
| 64 frames | 3766 / 2924 | |
| send and receive 1200 bytes through JNI | 4634 / 4566 | |
| `acquire` and `release` | 120 / 135 | |

On the JVM (`ScanInCompanyBenchmark`, JDK 21, two Apple M-series Macs, busy, base and new alternating) `indexOf` with nothing found goes from 411-567 to 133-241 ns, over pooled and direct memory alike. Byte by byte (about 950 to 1370 ns before, 950 to 1010 after), `getLong` (106 to 113), 64 frames (205 to 214) and `hashRange` (440 to 560) stay within the spread of the base, and nothing allocates. x86-64 was not measured again.

**Slower, and left:** `acquire` and `release` together, by 15 ns on ART: the handle is a larger object.

**Rejected for now:** slabs of the io pool from `ByteBuffer.allocateDirect`, whose memory on ART is a `byte[]` that does not move and has an address. Of eight rows only `fill` gains (4532 to 170 ns); the others are within 5 %. It costs Java heap: 8 MiB of runs take 8416 KiB of it, and today 64 KiB. And a trim gives nothing back until the collector runs.

**Held by** `BulkAccessCountTest`, in part: it counts the reads of the shared word loops (`indexOf`, `mismatch`, comparison, hash, XOR mask) over a counting memory, not their time. Nothing counts for a pooled handle, for `fill`, or for the loops of `BaseJvmBuffer`; those rows are this table alone.

## What a lent run costs

A reader outside the library that walks `ByteSegments.forEachRun` gets a view of its own per run: only an object that is never lent again can be refused for good once the run went back. The library's own readers walk `forEachRunInPlace`, which lends the memory.

| JVM, bytes per run lent | |
|---|---|
| `forEachRun` | 32: the view |
| `forEachRunInPlace` | 0 |
| either, while a second handle holds the run's memory (`share()`) | the same and one platform slice: each reader needs a cursor of its own |
| `StreamProcessor.readBufferScoped`, `readFrame` | 32 for each block: the view that ends with it |

The compiler may take a view away when the block is inlined and keeps nothing; the figures are for a view that is passed on.

A pooled handle is 32 B on the JVM: a header and five fields.

**Rejected:** the view kept on its link and lent again. Across values, a reader that kept it cannot tell the two lends apart. Within one value, a close on another thread can land while the view is made, and the next value is then lent a view of nothing.

**Held by** `ByteSegmentsAllocationTest` (the walks), `StreamProcessorSegmentsAllocationTest` and `StreamProcessorChunkAllocationTest` (the blocks) and `LockFreeBufferPoolAllocationTest` (the handle), each to the byte.

## Managed memory on native, crc32, and unaligned `indexOf` (alpha14)

Release build of the tests (`-PnativeReleaseTests`, `:buffer-pool:runReleaseProbe<Target>`), macOS arm64, BulkProbe over 64 KiB, best of seven
batches, ns per byte. The machine is shared; a figure is the minimum, which load does not inflate.

| function, memory kind | before | after | what changed |
|---|---|---|---|
| `xorMask`, managed (`ByteArrayBuffer`) | 0.263 | 0.031 | the class's own 4-byte loop is gone: the interface body runs `buf_xor_mask` over the pinned array; elsewhere a word at a time |
| `readText(Strict)`, managed | 1.917 | 0.186 | the C validator checks the bytes in one pass and the decode after it needs no check; the stdlib's strict decoder is a byte state machine |
| `crc32`, managed | 3.975 | 0.782 | slice-by-8, and the tables in an `IntArray` |
| `crc32`, native memory | 4.679 | 0.993 | same |
| `crc32`, pooled / slice | 4.985 / 4.735 | 1.293 / 0.967 | same |

What did not help, and why it is in the table: slice-by-8 over tables kept in a managed buffer measured 4.144 (no change from 3.975): a
managed buffer builds each 32-bit table entry from four byte loads, so eight lookups cost more than the eight steps they replace. The tables
are an `IntArray` (a load of one word on every platform).

`indexOf(Short/Int/Long)` from any byte (`aligned = false`) used to compare `getInt(pos + i)` at every start. It now scans for the value's first
byte a word a turn (`bulkIndexOf`) and compares the whole value only at a hit: 1/8 of the reads on a 64 KiB range with no false start
(`UnalignedIndexOfTest` counts them). Native memory already ran C for this; the gain is on JS and Wasm, which take the shared body.

The JS and Wasm digests (SHA-1, SHA-256, SHA-384, SHA-512 in `buffer-crypto`) absorbed a buffer through `get(i)` one byte at a time; `update` now
fills the block in runs with one bulk copy (`DigestSplitInvarianceTest` cuts every message at every block edge). Not measured: no release
figure for Node or Wasm was taken in this round.
