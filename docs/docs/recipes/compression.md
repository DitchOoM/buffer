---
sidebar_position: 4
title: Compression
---

# Compression

The `buffer-compression` module provides cross-platform compression and decompression using Gzip, Deflate, and Raw formats.

## Installation

```kotlin
dependencies {
    implementation("com.ditchoom:buffer:<latest-version>")
    implementation("com.ditchoom:buffer-compression:<latest-version>")
}
```

## Quick Start (All Platforms)

These examples work on **every supported platform**, including browser JavaScript.

### Compress and Decompress

```kotlin
import com.ditchoom.buffer.compression.*

// Compress
val data = "Hello, World!".toReadBuffer()
val compressed = compressAsync(data, CompressionAlgorithm.Gzip)

// Decompress
val decompressed = decompressAsync(compressed, CompressionAlgorithm.Gzip)
val text = decompressed.readText(decompressed.remaining())
```

### Round-Trip Example

```kotlin
suspend fun roundTrip(input: String): String {
    val compressed = compressAsync(input.toReadBuffer())
    val decompressed = decompressAsync(compressed)
    return decompressed.readText(decompressed.remaining())
}
```

## Streaming API

For large data or network scenarios where data arrives in chunks:

### Compress and Send Over Network

```kotlin
suspend fun sendCompressed(socket: Socket, data: String) {
    SuspendingStreamingCompressor.create(CompressionAlgorithm.Gzip).use(
        onOutput = { chunk ->
            try {
                socket.write(chunk)
            } finally {
                chunk.freeIfNeeded()
            }
        },
    ) { compress ->
        compress(data.toReadBuffer())
    }
}
```

`use` passes every chunk to `onOutput`, those of `finish()` too, and closes. A chunk belongs to `onOutput` once it is given it, also when `onOutput` throws or is cancelled: free it in a `finally`. What you pass to `compress` or `decompress` is yours again when the call returns.

### Flush vs Finish

The streaming compressor provides two ways to emit output:

- **`flush()`** - Produces output that can be immediately decompressed, but keeps the stream open for more data. The output ends with a sync marker (`00 00 FF FF`).
- **`finish()`** - Finalizes the stream and produces the final output. The stream cannot accept more data after this.

Use `flush()` when you need independently decompressible messages within a single compression context:

```kotlin
fun send(chunk: ReadBuffer) = try { socket.write(chunk) } finally { chunk.freeIfNeeded() }

val compressor = StreamingCompressor.create(algorithm = CompressionAlgorithm.Raw)
try {
    // First message - can be decompressed immediately
    compressor.compress("message1".toReadBuffer()) {}
    compressor.flush(::send)

    // Second message - still using same compression context
    compressor.compress("message2".toReadBuffer()) {}
    compressor.flush(::send)

    // When done, call finish
    compressor.finish(::send)
} finally {
    compressor.close()
}
```

:::note
`flush()` is not supported in browser JavaScript. Use `finish()` instead, or check `supportsSyncCompression` before using `flush()`.
:::

### Receive and Decompress from Network

```kotlin
suspend fun receiveDecompressed(socket: Socket): PlatformBuffer {
    val output = mutableListOf<ReadBuffer>()
    // Throws a CompressionException when the stream did not end where its format says
    SuspendingStreamingDecompressor.create(CompressionAlgorithm.Gzip).use(onOutput = { output += it }) { decompress ->
        while (socket.hasData()) decompress(socket.read())
    }
    // Combine chunks
    val totalSize = output.sumOf { it.remaining() }
    val result = BufferFactory.Default.allocate(totalSize.bytes)
    output.forEach { result.write(it) }
    output.freeAll()
    result.resetForRead()
    return result
}
```

### The End of a Stream

`finish()` checks that the stream has ended where its format says it does, and throws a `CompressionException` when it has not. One-shot `decompress` gives a `CompressionResult.Failure` and `decompressAsync` throws, by the same rule on every platform:

| Format | What `finish()` asks for |
|---|---|
| Gzip | the whole trailer, with the right CRC and length; further members are read too (not in a browser) |
| Deflate | the whole trailer, with the right checksum |
| Raw | a final block, or the end of a flushed block: a permessage-deflate message ends there, with or without its marker `00 00 FF FF` |

- Nothing may follow the end. Zeros that pad a gzip file to a block, as on a tape, count as something: cut them off first.
- No bytes at all are no stream. An HTTP body of no bytes is empty also when its `Content-Encoding` says gzip: do not call `finish()` for it.
- After `finish()` a decompressor takes no more until `reset()`. When `decompress`, `flush` or `finish` throws, every further call throws until `reset()`.
- `release()` of a `StreamProcessor` and `close()` only free. Call `finish()` to ask for the end.

In a browser the stream is read by `DecompressionStream`: gzip of one member and zlib, no raw deflate, and all output comes with `finish()` (`flush()` is the same there). On Node too a decompressor gives no output before `flush()` or `finish()`.

## Compression Algorithms

```kotlin
// Gzip - most common for HTTP, includes headers and CRC
CompressionAlgorithm.Gzip

// Deflate - zlib format with header/trailer
CompressionAlgorithm.Deflate

// Raw - no headers, for custom protocols or when you manage framing yourself
CompressionAlgorithm.Raw
```

## Sync Flush Marker Handling

Some protocols (like WebSocket permessage-deflate) require stripping or appending the deflate sync marker (`00 00 FF FF`). The buffer module provides utilities for this:

### Convenience Functions

For most use cases, use the high-level functions:

```kotlin
// Compress with sync flush and strip the marker
val compressed = compressWithSyncFlush(data.toReadBuffer())

// Decompress data that had the marker stripped
val decompressed = decompressWithSyncFlush(compressed)
```

### Low-Level Utilities

For more control, use the extension functions directly:

```kotlin
// Strip the sync marker from the end of compressed data
val stripped = compressedBuffer.stripSyncFlushMarker()
```

### Manual Marker Handling

When decompressing data that had the sync marker stripped, feed the marker as a separate buffer to avoid copying the compressed data:

```kotlin
val decompressor = SuspendingStreamingDecompressor.create(CompressionAlgorithm.Raw)
try {
    val output = mutableListOf<ReadBuffer>()
    output += decompressor.decompress(compressedData)

    // Feed the sync marker separately (no copy of compressed data)
    val marker = BufferFactory.Default.allocate(4.bytes)
    marker.writeInt(DeflateFormat.SYNC_FLUSH_MARKER)
    marker.resetForRead()
    output += decompressor.decompress(marker)
    output += decompressor.finish()

    // Combine output chunks...
} finally {
    decompressor.close()
}
```

### The Sync Marker Constant

The marker value is available as a constant:

```kotlin
DeflateFormat.SYNC_FLUSH_MARKER  // 0x0000FFFF (00 00 FF FF)
```

:::note
These utilities work with raw deflate (`CompressionAlgorithm.Raw`). The sync marker is a deflate format concept, not specific to any protocol.
:::

## Compression Levels

Control the speed/size tradeoff:

```kotlin
// Fastest compression
compressAsync(data, level = CompressionLevel.BestSpeed)

// Smallest output
compressAsync(data, level = CompressionLevel.BestCompression)

// Balanced (default)
compressAsync(data, level = CompressionLevel.Default)

// Custom level 0-9
compressAsync(data, level = CompressionLevel.Custom(4))
```

## Handling Large Files

For large files, process in chunks to avoid loading everything into memory:

```kotlin
suspend fun compressFile(input: FileChannel, output: FileChannel) {
    val chunkSize = 64 * 1024  // 64KB chunks

    SuspendingStreamingCompressor.create(CompressionAlgorithm.Gzip).use(
        onOutput = { try { output.write(it) } finally { it.freeIfNeeded() } },
    ) { compress ->
        val buffer = BufferFactory.Default.allocate(chunkSize.bytes)

        while (input.read(buffer) > 0) {
            buffer.resetForRead()
            compress(buffer)
            buffer.resetForWrite() // yours again: compress has returned
        }
        buffer.freeIfNeeded()
    }
}
```

## HTTP Response Decompression

Common pattern for handling gzipped HTTP responses:

```kotlin
suspend fun fetchAndDecompress(url: String): String {
    val response = httpClient.get(url) {
        header("Accept-Encoding", "gzip")
    }

    val contentEncoding = response.headers["Content-Encoding"]
    val body = response.body

    return if (contentEncoding == "gzip") {
        val decompressed = decompressAsync(body, CompressionAlgorithm.Gzip)
        decompressed.readText(decompressed.remaining())
    } else {
        body.readText(body.remaining())
    }
}
```

---

## Platform Optimizations

The examples above use the async API which works everywhere. On platforms with synchronous compression support, you can use more efficient APIs.

### Platform Support Matrix

| Platform | Sync API | Async API | Engine |
|----------|----------|-----------|--------|
| JVM | ✅ | ✅ | java.util.zip |
| Android | ✅ | ✅ | java.util.zip |
| iOS/macOS | ✅ | ✅ | zlib |
| Linux Native | ✅ | ✅ | zlib |
| JS (Node.js) | ✅ | ✅ | zlib module |
| JS (Browser) | ❌ | ✅ | CompressionStream |
| WasmJS (Node.js) | ✅ | ✅ | zlib module |
| WasmJS (Browser) | ❌ | ✅ | CompressionStream |

### Check Platform Support at Runtime

```kotlin
if (supportsSyncCompression) {
    // Use faster sync API
} else {
    // Fall back to async API (browser JS)
}
```

### One-Shot API (Non-Browser Only)

For simple cases where you have all data upfront:

```kotlin
// Only available when supportsSyncCompression == true
val original = "Hello, World!".toReadBuffer()
val compressed = compress(original, CompressionAlgorithm.Gzip).getOrThrow()
val decompressed = decompress(compressed, CompressionAlgorithm.Gzip).getOrThrow()
```

Handle errors explicitly:

```kotlin
when (val result = compress(buffer, CompressionAlgorithm.Gzip)) {
    is CompressionResult.Success -> println("Compressed: ${result.buffer.remaining()} bytes")
    is CompressionResult.Failure -> println("Failed: ${result.message}")
}

// Or use convenience methods
val buffer = compress(data, algorithm).getOrThrow()  // throws on failure
val buffer = compress(data, algorithm).getOrNull()   // null on failure
```

### Synchronous Streaming API (Non-Browser Only)

The sync API avoids coroutine overhead and is slightly faster:

```kotlin
// Compression with callback
StreamingCompressor.create(CompressionAlgorithm.Gzip).use(
    onOutput = { compressedChunk ->
        try { socket.write(compressedChunk) } finally { compressedChunk.freeIfNeeded() }
    }
) { compress ->
    compress("First chunk".toReadBuffer())
    compress("Second chunk".toReadBuffer())
    compress("Third chunk".toReadBuffer())
}

// Decompression with callback
StreamingDecompressor.create(CompressionAlgorithm.Gzip).use(
    onOutput = { decompressedChunk ->
        try { processData(decompressedChunk) } finally { decompressedChunk.freeIfNeeded() }
    }
) { decompress ->
    decompress(compressedChunk1)
    decompress(compressedChunk2)
}
```

### Sync Compression with Suspending I/O

When reading from a network socket (suspending) but using sync compression:

```kotlin
val output = mutableListOf<ReadBuffer>()
try {
    StreamingCompressor.create(CompressionAlgorithm.Gzip).useSuspending(
        onOutput = { chunk -> output += chunk } // cannot suspend: collect
    ) { compress ->
        while (socket.hasData()) {
            val data = socket.read()  // suspend call is OK here
            compress(data)            // sync compression
        }
    }
    output.forEach { file.write(it) }
} finally {
    output.freeAll()
}
```

### Choosing the Right API

```kotlin
suspend fun compressEfficiently(data: ReadBuffer): List<ReadBuffer> {
    return if (supportsSyncCompression) {
        // Platform supports sync - use one-shot for simplicity
        listOf(compress(data, CompressionAlgorithm.Gzip).getOrThrow())
    } else {
        // Browser - must use async
        val output = mutableListOf<ReadBuffer>()
        SuspendingStreamingCompressor.create(CompressionAlgorithm.Gzip).use(onOutput = { output += it }) { compress -> compress(data) }
        output
    }
}
```

---

## StreamProcessor Integration

For protocol parsing scenarios where you receive compressed data and need to parse structured content:

```kotlin
withPool { pool ->
    val processor = StreamProcessor.builder(pool)
        .decompress(CompressionAlgorithm.Gzip)
        .build()

    try {
        // Append compressed chunks as they arrive
        processor.append(compressedChunk1)
        processor.append(compressedChunk2)
        processor.finish()  // Signal no more input

        // Parse the decompressed data
        val messageType = processor.peekByte()
        val length = processor.peekInt(offset = 1)
        processor.skip(5)  // Skip header
        processor.readBufferScoped(length) { handleMessage(messageType, this) }
    } finally {
        processor.release()
    }
}
```

### With Network I/O

```kotlin
withPool { pool ->
    val processor = StreamProcessor.builder(pool)
        .decompress(CompressionAlgorithm.Gzip)
        .build()

    try {
        // Read from socket and decompress on the fly
        while (socket.hasData()) {
            processor.append(socket.read())  // socket.read() suspends
        }
        processor.finish()

        // Parse multiple messages from the stream
        while (processor.available() >= 4) {
            val length = processor.peekInt()
            if (processor.available() < 4 + length) break

            processor.skip(4)
            processor.readBufferScoped(length) { handleMessage(this) }
        }
    } finally {
        processor.release()
    }
}
```

### Browser JavaScript (Async-Only)

For browser JS, use `buildSuspending()`:

```kotlin
val processor = StreamProcessor.builder(pool)
    .decompress(CompressionAlgorithm.Gzip)
    .buildSuspending()  // Returns SuspendingStreamProcessor

processor.append(chunk)  // suspend function
processor.finish()
processor.readBufferScoped(processor.available()) { handleMessage(this) }
processor.release()
```

---

## Memory Management

### Choosing a Buffer Factory

Compressor and decompressor output buffers are allocated through a `BufferFactory`.
Pass `bufferFactory` to control the allocation strategy — every `create` function
accepts it, including the suspending variants:

```kotlin
// Direct/native memory (default) - best for I/O
SuspendingStreamingCompressor.create(
    algorithm = CompressionAlgorithm.Gzip,
    bufferFactory = BufferFactory.Default,
)

// Heap memory - faster allocation, no native cleanup
SuspendingStreamingCompressor.create(
    algorithm = CompressionAlgorithm.Gzip,
    bufferFactory = BufferFactory.managed(),
)
```

### Output Buffer Size

The synchronous `StreamingCompressor` / `StreamingDecompressor` let you tune the
output chunk size (the suspending variants do not expose this):

```kotlin
import com.ditchoom.buffer.KiB

// Smaller chunks - lower latency, more overhead
StreamingCompressor.create(
    algorithm = CompressionAlgorithm.Gzip,
    outputBufferSize = 4.KiB,
)

// Larger chunks - higher throughput, more memory
StreamingCompressor.create(
    algorithm = CompressionAlgorithm.Gzip,
    outputBufferSize = 64.KiB,
)
```

### Window Size (`WindowBits`)

`StreamingCompressor.create` accepts a `windowBits` argument that sets the log2 size
of zlib's LZ77 sliding window. A smaller window uses less memory at some cost to the
compression ratio.

```kotlin
// Algorithm default - 15-bit / 32 KB window
StreamingCompressor.create(algorithm = CompressionAlgorithm.Raw)

// Smaller 512-byte window (9 bits) - lower memory
StreamingCompressor.create(
    algorithm = CompressionAlgorithm.Raw,
    windowBits = WindowBits(9),
)
```

`WindowBits` is range-checked: only `WindowBits.Default` or `WindowBits(9..15)` are
representable (`WindowBits.Min` is 9, `WindowBits.Max` is 15). zlib rejects a window
size of 8, so it is unrepresentable by construction.

:::warning Platform support
**Linux native**, **Apple** (system zlib), and **JS/WasmJS under Node.js** honor a custom
`windowBits`. `java.util.zip.Deflater` (JVM/Android) has no window-size knob, and browser
JS/WasmJS (`CompressionStream`) don't expose one either — on those platforms the argument
is **silently ignored** and the algorithm default is used. Round-trips still succeed
everywhere because the decompressor also falls back to the default. Check
`supportsCustomWindowBits` before relying on a specific window size:

```kotlin
if (supportsCustomWindowBits) {
    StreamingCompressor.create(
        algorithm = CompressionAlgorithm.Raw,
        windowBits = WindowBits(12),
    )
}
```
:::

---

## Best Practices

1. **Start with the async API** - Works everywhere, including browser JS
2. **Use `use` with `onOutput`** - It passes on all output, that of `finish()` too, and closes; the suspending API has it as well
3. **Use Gzip for HTTP** - Standard compression for web
4. **Check `supportsSyncCompression`** - Before using sync APIs
5. **Process in chunks** - For large files, stream data through
6. **Use StreamProcessor for protocols** - Combines decompression with parsing

