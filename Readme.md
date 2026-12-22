Buffer
==========

See the [project website][docs] for documentation and APIs.

**Kotlin Multiplatform byte buffers — same code on JVM, Android, iOS, macOS, Linux, JS, and WASM with zero-copy performance.**

Buffer gives you one `ReadBuffer`/`WriteBuffer` API that delegates to platform-native types — `ByteBuffer` on JVM, `NSData` on Apple, `malloc` on Linux, `Uint8Array` on JS — so data never copies between your code and the OS.

[![Maven Central](https://img.shields.io/maven-central/v/com.ditchoom/buffer.svg)](https://central.sonatype.com/artifact/com.ditchoom/buffer)
[![OpenSSF Scorecard](https://api.securityscorecards.dev/projects/github.com/DitchOoM/buffer/badge)](https://scorecard.dev/viewer/?uri=github.com/DitchOoM/buffer)

## Why Buffer?

**Why not just use `ByteArray`?**

| Concern | ByteArray | Buffer |
|---------|-----------|--------|
| Platform I/O | Copy into `ByteBuffer`/`NSData`/`Uint8Array` every time | Zero-copy — delegates to the native type directly |
| Memory reuse | Allocate per request, GC cleans up | `BufferPool` — acquire, use, release, same buffer reused |
| Fragmented data | Manual accumulator + boundary tracking | `StreamProcessor` — peek/read across chunk boundaries |
| Compression | Platform-specific zlib wrappers | `compress()`/`decompress()` on any `ReadBuffer` |
| Cross-platform | Only type that's truly portable | Same API on JVM, Android, iOS, macOS, Linux, JS, WASM |

## Installation

7.0 is in alpha (`7.0.0-alphaNN`); the latest stable release is 6.x. Use `buffer-bom` to keep every module on one version:

```kotlin
plugins {
    id("com.google.devtools.ksp") version "<ksp-version>" // Only needed for codec code generation
}

dependencies {
    // One version for every module below (then leave the per-module versions off)
    implementation(platform("com.ditchoom:buffer-bom:<latest-version>"))

    // Core buffer library
    implementation("com.ditchoom:buffer:<latest-version>")

    // Optional: Protocol codecs (annotation-driven code generation)
    implementation("com.ditchoom:buffer-codec:<latest-version>")
    ksp("com.ditchoom:buffer-codec-processor:<latest-version>")
    // Optional: codec wire-compat gate — apply the plugin in the plugins {} block:
    //   id("com.ditchoom.buffer.codec") version "<latest-version>"

    // Optional: Compression (gzip, deflate)
    implementation("com.ditchoom:buffer-compression:<latest-version>")

    // Optional: Buffer pools
    implementation("com.ditchoom:buffer-pool:<latest-version>")
}
```

Find the latest version on [Maven Central](https://central.sonatype.com/artifact/com.ditchoom/buffer).

## Modules

| Module | Description |
|--------|-------------|
| `buffer` | Core `ReadBuffer`/`WriteBuffer` interfaces and factories, `SecureBuffer` and `BufferFactory.secure()` (buffers wiped when freed); depends on the Kotlin standard library only |
| `buffer-pool` | `BufferPool`, `withPooling()`, `ChainedWriteBuffer`, `BufferFactory.counting()` |
| `buffer-text` | Text beyond UTF-8: other charsets (`readText(n, charset)`, `writeText(text, charset)`), `readLine()`, decimal parsing. UTF-8 `readText`/`writeText`/`readText`/`writeText` are in `buffer` |
| `buffer-codec` | `StreamProcessor`, `Codec<T>` interface (operates directly on `ReadBuffer`/`WriteBuffer`), annotations for code generation |
| `buffer-codec-processor` | KSP processor — generates `Codec` implementations from `@ProtocolMessage` annotations |
| `buffer-codec-schema` | Wire-format schema descriptor model, parser, and drift classifier (shared by the processor and the Gradle plugin) |
| `buffer-codec-gradle-plugin` | Gradle plugin (`com.ditchoom.buffer.codec`) — baselines the wire shape and fails the build on breaking drift |
| `buffer-compression` | `compress()`/`decompress()` (gzip, deflate) on `ReadBuffer` |
| `buffer-bom` | One version for all of the above and below |
| `buffer-flow` | Retired at 7.0; 6.x and 7.0.0-alpha01/02 remain on Maven Central |
| `buffer-crypto` | Hashing (SHA family, HMAC, HKDF, CRC-32), AEAD, signatures, key agreement, `secureRandom`, persistent `KeyStore` |
| `buffer-codec-kotlinx-serialization` | `KotlinxCodec`: a `Codec<T>` that streams UTF-8 JSON through kotlinx-serialization, no whole-document `String` |
| `buffer-kotlinx-io` | Zero-/single-copy bridges to `kotlinx-io` `RawSource`/`RawSink`/`Buffer` |
| `buffer-ktor` | Ktor IO/HTTP interop: channel bridges, `BufferCodecConverter`, WebSocket masking |
| `buffer-okio` | Okio interop: `Source`/`Sink`/`BufferedSource` bridges |
| `buffer-sqldelight` | SQLDelight `ColumnAdapter` (copy-at-boundary) for storing buffers as BLOBs |

## Java modules (JPMS)

Every JVM jar carries a stable `Automatic-Module-Name`: `com.ditchoom.` plus the artifact id with `-` as `.` (`buffer` is `com.ditchoom.buffer`, `buffer-pool` is `com.ditchoom.buffer.pool`; the three exceptions are `com.ditchoom.buffer.kotlinxio`, `com.ditchoom.buffer.codec.kotlinx` and `com.ditchoom.buffer.codec.gradle`). No jar has a `module-info`, and no package is in two jars (`checkJarModules` fails the build otherwise).

A named application module that uses `buffer` must write:

```java
module my.app {
    requires com.ditchoom.buffer;
    requires jdk.unsupported;   // buffer reads native memory through sun.misc.Unsafe; an automatic module cannot require it for you
}
```

On the class path nothing is needed. On JDK 17, code that hands a direct buffer's address to native code (JNI) also needs `--add-opens java.base/java.nio=com.ditchoom.buffer` on the module path, or `=ALL-UNNAMED` on the class path. JDK 21 and later bind through FFM and need `--enable-native-access=com.ditchoom.buffer` (or `ALL-UNNAMED`) instead.

## Quick Example

```kotlin
import com.ditchoom.buffer.readText
import com.ditchoom.buffer.writeText

// Works identically on JVM, Android, iOS, macOS, Linux, JS, WASM
val buffer = BufferFactory.Default.allocate(1024.bytes)
buffer.writeInt(42)
buffer.writeText("Hello!")
buffer.resetForRead()

val number = buffer.readInt()     // 42
val text = buffer.readText(6)   // "Hello!"
```

> **Tip:** Always allocate through `BufferFactory` (`Default` / `managed()` / `shared()` / `deterministic()`). Factories compose with pooling, deterministic cleanup, and custom allocation strategies. For structured binary data, use [Protocol Codecs](#protocol-codecs--stop-hand-writing-parsers) instead of manual read/write sequences.

## Protocol Codecs — Stop Hand-Writing Parsers

For structured data, **always use `buffer-codec`** instead of manual `readInt()`/`writeInt()` sequences. Hand-written encode/decode is error-prone (field order mismatches, type mismatches) and doesn't guarantee round-trip correctness. Define a data class, annotate it, and the codec writes itself:

```kotlin
@ProtocolMessage
data class SensorReading(
    val sensorId: UShort,       // 2 bytes
    val temperature: Int,       // 4 bytes
    @LengthPrefixed val label: String,  // 2-byte length prefix + UTF-8
)
```

The KSP processor generates a full `Codec<SensorReading>` — encode, decode, and wireSize — at compile time:

```kotlin
val buffer = BufferFactory.Default.allocate(64.bytes)
SensorReadingCodec.encode(buffer, reading, EncodeContext.Empty)
buffer.resetForRead()

val decoded = SensorReadingCodec.decode(buffer, DecodeContext.Empty)
```

Annotations cover common binary protocol patterns:

- `@LengthPrefixed(prefix)` — length-prefixed strings (1, 2, or 4 byte prefix)
- `@RemainingBytes` — consume all remaining bytes
- `@LengthFrom("field")` — string length from a preceding numeric field
- `@WireBytes(n)` — custom wire width for numeric fields (e.g., 3-byte integers)
- `@WireOrder(order)` — per-field byte order override (big/little endian)
- `@When("expr")` — conditional nullable fields
- `@UseCodec(codec)` — delegate to an existing `Codec` object
- `@Payload` — generic payload type parameter
- `@PacketType(value, wire)` on sealed interface variants — auto-dispatched decode; `wire` for spec-compliant encode values
- `@DispatchOn(Discriminator::class)` + `@DispatchValue` — custom multi-byte or bit-packed discriminator dispatch
- `@FramedBy(codec, after)` — framework-owned length framing computed from and bounding a sealed message's body
- `@ForwardCompatible(unknown)` + `@UnknownVariant` — skip and preserve unrecognized sealed variants byte-identically (forward-compatible relay/persistence)
- Value classes wrapping primitives — zero-overhead typed wrappers (e.g., `value class PacketId(val raw: UShort)`)

Generated codecs whose shape frames also provide `frameSize(stream)` for zero-boilerplate stream framing and `CodecContext` for typed runtime configuration through codec chains.

Generated codecs implement the same `Codec<T>` interface used for manual codecs, so all patterns (streaming, round-trip testing, composition) work unchanged.

> **Note:** Generated code appears after compilation (`./gradlew build`). IDE features like autocomplete and navigation for generated codecs require an initial build.

See the [full protocol codecs guide](docs/docs/recipes/protocol-codecs.md) for details.

### Guard against wire-breaking changes (experimental)

Because codecs encode **positionally**, edits like reordering an enum, inserting a field, or
changing a wire width silently break peers already on the wire — and round-trip tests can't catch
them (the same new code encodes and decodes). The `com.ditchoom.buffer.codec` Gradle plugin
baselines your protocol's wire shape into a committed, diffable file and fails the build when a
change is wire-breaking:

```kotlin
// settings.gradle.kts — the plugin is on Maven Central, not the Gradle Plugin Portal
pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}
```

```kotlin
// build.gradle.kts
plugins {
    id("com.ditchoom.buffer.codec") version "<latest-version>"
}

codecSchema {
    failOnBreaking.set(true) // fail on breaking drift (default: warn only)
}
```

The first `check` writes `src/codecSchema/codec-schema.txt` — commit it. After an intentional wire
change, run `./gradlew updateCodecSchema` and commit the diff. See the
[plugin README](buffer-codec-gradle-plugin/README.md) for the full drift-classification table and
workflow.

## Buffer Pooling

Allocate once, reuse for every request — no GC pressure:

```kotlin
withPool(defaultBufferSize = 8192) { pool ->
    repeat(10_000) {
        pool.withBuffer(1024) { buffer ->
            buffer.writeInt(requestId)
            buffer.writeText(payload)
            buffer.resetForRead()
            sendToNetwork(buffer)
        } // buffer returned to pool, not GC'd
    }
} // pool cleared
```

Without pooling: 10,000 requests = 10,000 allocations. With pooling: 10,000 requests = ~64 allocations (`maxPoolSize`).

## Stream Processing

Parse protocols that span chunk boundaries — no manual accumulator code:

```kotlin
val processor = StreamProcessor.create(pool)

// Chunks arrive from the network
processor.append(chunk1)  // partial message
processor.append(chunk2)  // rest of message + start of next

// Parse length-prefixed messages across boundaries
while (processor.available() >= 4) {
    val length = processor.peekInt()
    if (processor.available() < 4 + length) break  // wait for more data
    processor.skip(4)
    // readBufferScoped auto-releases the buffer back to the pool
    val message = processor.readBufferScoped(length) {
        MyMessage(readInt(), readText(remaining()))
    }
    handleMessage(message)
}
```

> **`readBufferScoped` vs `readBuffer`**: Prefer `readBufferScoped` — it passes the buffer to your
> block as a receiver and automatically releases it back to the pool. `readBuffer` returns an
> unmanaged buffer that is **not** returned to the pool, which can cause pool exhaustion under load.

## Compression

Compress and decompress any `ReadBuffer` — works on all platforms:

```kotlin
val data = "Hello, World!".toReadBuffer()
val compressed = compress(data, CompressionAlgorithm.Gzip).getOrThrow()
val decompressed = decompress(compressed, CompressionAlgorithm.Gzip).getOrThrow()
```

## Deterministic Memory

For explicit memory management without relying on GC:

```kotlin
BufferFactory.deterministic().allocate(8192.bytes).use { buffer ->
    buffer.writeInt(42)
    buffer.writeText("Hello")
    buffer.resetForRead()
    // Use buffer...
} // Memory freed immediately
```

## Platform Implementations

| Platform | Native Type | Notes |
|----------|-------------|-------|
| JVM | `java.nio.ByteBuffer` | Direct buffers for zero-copy NIO |
| Android | `ByteBuffer` + `SharedMemory` | IPC via Parcelable |
| iOS/macOS | `NSMutableData` | Foundation integration |
| JavaScript | `Uint8Array` | `SharedArrayBuffer` support |
| WASM | `LinearBuffer` / `ByteArrayBuffer` | Zero-copy JS interop |
| Linux | `NativeBuffer` (malloc/free) | Zero-copy io_uring I/O |

## Part of the DitchOoM Stack

Buffer is the foundation for the [Socket](https://github.com/DitchOoM/socket) library — cross-platform TCP + TLS that streams these same `ReadBuffer`/`WriteBuffer` types.

```
┌─────────────────────────────┐
│  Your Protocol              │
├─────────────────────────────┤
│  buffer-codec               │  ← com.ditchoom:buffer-codec (+ KSP processor)
├─────────────────────────────┤
│  socket (TCP + TLS)         │  ← com.ditchoom:socket
├─────────────────────────────┤
│  buffer-compression         │  ← com.ditchoom:buffer-compression
├─────────────────────────────┤
│  buffer-pool                │  ← com.ditchoom:buffer-pool
├─────────────────────────────┤
│  buffer                     │  ← com.ditchoom:buffer
└─────────────────────────────┘
```

## License

    Copyright 2022 DitchOoM

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

       http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.

[docs]: https://ditchoom.github.io/buffer/
