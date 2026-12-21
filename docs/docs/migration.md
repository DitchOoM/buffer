---
sidebar_position: 3
title: Migration Guide
---

# Migration Guide

This guide covers breaking changes between major releases. The [v6 → v7](#v6-v7)
section is newest, then [v5 → v6](#v5-v6); the v4 → v5 and v3 → v4 guides follow below.

## v6 → v7 {#v6-v7}

### Frame detection: `frameSize` replaces `peekFrameSize`, and `Codec` is no longer a `FrameDetector`

`FrameDetector.peekFrameSize(stream, baseOffset): PeekResult` is replaced by
`FrameDetector.frameSize(stream, baseOffset): FrameSize`. `PeekResult` (and the `VarLenPeek` /
`VariableLengthCodec.peekValue` pair) are removed. `Codec<T>` no longer extends `FrameDetector`: a
codec that frames a stream says so by implementing it, and the generator emits `frameSize` (and the
interface) only for shapes that frame, so `FooCodec.frameSize(...)` compiles if and only if the
shape frames.

| v6 | v7 |
|----|----|
| `Codec<T>` = `Encoder` + `Decoder` + `FrameDetector` | `Codec<T>` = `Encoder` + `Decoder`; add `FrameDetector` to frame |
| `peekFrameSize(stream, baseOffset): PeekResult` | `frameSize(stream, baseOffset): FrameSize` |
| `PeekResult.Complete(n)` (only once all `n` bytes had arrived) | `FrameSize.declared(headerBytes, bodyBytes)`, declared as soon as the length field arrives |
| `PeekResult.NeedsMoreData` | `FrameSize.NeedsMoreData` |
| `PeekResult.NoFraming` (a runtime answer from every codec) | `FrameSize.Unframed`, only from a `FrameDetector` that chooses to; an unframable generated codec has no `frameSize` |
| `VariableLengthCodec.peekValue(): VarLenPeek<T>` | implement `frameSize` (the width) and `peekInteger(): PeekedInteger` |
| `Codec<T>.readFrame(stream)` | `readFrame` on a `Decoder<T> & FrameDetector`; throws `UnframedCodecException` instead of `IllegalStateException` |

`FrameSize` is a value class over one `Long` (no allocation on the hot path); read it with `fold`
or `foldTotal`. A declared size is checked against `MaxFrameBytesKey` as soon as it is declared, so
a peer that declares an oversized frame and never sends it is rejected early (#308). Generic code
that called `peekFrameSize` on a `Codec<T>` needs its bound widened to
`<C> where C : Decoder<T>, C : FrameDetector` (#358).

A `BoundingLengthCodec` may override `peekLength(stream, baseOffset): FrameSize` with primitive
peeks; the default decodes the length from a peeked view (it allocates).

### Sizes are `ByteCount`

A size, capacity or limit that a caller configures or receives is a `ByteCount` (`4.KiB`, `1500.bytes`), not an `Int` or `Long`. Positions, indices, offsets,
`limit`, `remaining()`, a buffer's `capacity`, and the length of a read, slice or skip stay `Int`: they are cursors, bounded by the one buffer they point into.
There are no `Int` overloads. Import the builders (`com.ditchoom.buffer.bytes`, `KiB`, `MiB`) and convert at an `Int`-only boundary with `toIntOrThrow()`.

```kotlin
// before
val buffer = BufferFactory.Default.allocate(1024)
val pool = BufferPool(defaultBufferSize = 8192)
// after
val buffer = BufferFactory.Default.allocate(1024.bytes)
val pool = BufferPool(defaultBufferSize = 8.KiB)
```

| Declaration | Before | After |
|---|---|---|
| `BufferFactory.allocate(size, byteOrder)` and every override | `size: Int` | `size: ByteCount` |
| `BufferFactory.withSizeLimit(maxBytes)` | `Int` | `ByteCount` |
| `PlatformBuffer.configureWasmMemory` | `initialSizeMB: Int, maxSizeMB: Int` | `initialSize: ByteCount, maxSize: ByteCount` |
| `BufferPool.acquire(minSize)`, `acquireRaw(minSize)` | `Int = 0` | `ByteCount = ByteCount.ZERO` |
| `BufferPool(...)`, `withPool(...)`, `BufferPool.withBuffer(...)`: `defaultBufferSize`, `minSize` | `Int` | `ByteCount` |
| `DEFAULT_FILE_BUFFER_SIZE` | `const val Int` | `val ByteCount` |
| `ChainedWriteBuffer(maxBytes)` | `Int` | `ByteCount` |
| `CountingBufferFactory.allocatedBytes`, `largestAllocationSize` | `Long`, `Int` | `ByteCount` |
| `SecurePool(bufferSize, minSize)` | `Int` | `ByteCount` |
| `BufferFactory.secure(maxAllocationBytes)`, `DEFAULT_MAX_SECURE_ALLOCATION_BYTES` | `Int`, `const val Int` | `ByteCount`, `val ByteCount` |
| `cryptoRandom(size)` | `Int` | `ByteCount` |
| `KeyAgreementCurve.publicKeyBytes`, `privateKeyBytes`, `sharedSecretBytes` | `Int` | `ByteCount` |
| `AeadKey` / `AesEcb` key `sizeBytes`; `Pbkdf2` `blockBytes` | `Int` | `ByteCount` |
| `compress` / `decompress` `expectedOutputSize`; streaming `outputBufferSize`, `expectedSize` | `Int` | `ByteCount` |
| `DEFAULT_MAX_FRAME_BYTES`, `MaxFrameBytesKey` | `Int`, `DecodeKey<Int>` | `ByteCount`, `DecodeKey<ByteCount>` |
| `FrameTooLargeException(declaredBytes, maxBytes)` and the frame-limit helpers | `Long`, `Int` | `ByteCount` |
| Decode failure fields `declaredBytes`, `availableBytes`, `consumedBytes`, `regionBytes`; encode failure fields `declaredBytes`, `writtenBytes`, `maxBytes`, `byteCount`; wire failure `totalBytes`, `limit`, `bytes` | `Int` / `Long` | `ByteCount` |
| `BoundingLengthCodec.maxWireSize`; LEB128 codec `maxBytes` | `Int` | `ByteCount` |
| `WireSize.exact(bytes: Int)` | `Int` overload | removed; use `WireSize.exact(n.bytes)` |
| `BufferStream(buffer, chunkSize)` | `Int = 1024` | `ByteCount = 1.KiB` |
| `buffer-ktor` frame streaming `chunkSize` | `Int` | `ByteCount` |
| `buffer-codec-parity` `ParityCase.maxPacketBytes` | `Int` | `ByteCount` |

### Modules and moved names

7.0 splits the old `buffer` and `buffer-crypto` artifacts into focused modules and adds a BOM. Package names inside
a moved type do not change except where noted, so most call sites only need a new dependency.

| What | Was in | Now in | Note |
|---|---|---|---|
| `BufferPool`, `ThreadingMode`, `PoolStats`, `createBufferPool`, `withPool`, `withBuffer`, `ChainedWriteBuffer`, `ChainSeal`, `ChainStateException`, `PrefixSlot`, `RawPoolApi`, `RawReleaseException` (`com.ditchoom.buffer.pool`) | `buffer` | `buffer-pool` | same names; `buffer-codec`, `buffer-crypto` and `buffer-compression` bring it in |
| `withPooling`, `counting`, `CountingBufferFactory` (`com.ditchoom.buffer.pool`) | `buffer` (`com.ditchoom.buffer`) in 6.x | `buffer-pool` (`com.ditchoom.buffer.pool`) | same names; the package changes: `import com.ditchoom.buffer.withPooling` → `import com.ditchoom.buffer.pool.withPooling`, likewise `counting` and `CountingBufferFactory`; no typealiases |
| `PoolReleasable` | `buffer` (`com.ditchoom.buffer.pool`) | `buffer` (`com.ditchoom.buffer`) | same module, new package: `import com.ditchoom.buffer.pool.PoolReleasable` → `import com.ditchoom.buffer.PoolReleasable`; `buffer-pool` now owns all of `com.ditchoom.buffer.pool` and `buffer` declares none of it (checked by `scripts/check-split-packages.py`) |
| `StreamProcessor`, `StreamProcessorBuilder`, `SuspendingStreamProcessor`, `AutoFillingSuspendingStreamProcessor`, `BufferStream`, `BufferChunk`, `StreamTransform` (was `TransformSpec`), `SegmentSink`, `EndOfStreamException` (`com.ditchoom.buffer.stream`) | `buffer` | `buffer-codec` | same names; `buffer-compression` brings it in |
| `SecureBuffer`, `secure`, `toSecureBuffer`, `DEFAULT_MAX_SECURE_ALLOCATION_BYTES` | `buffer-crypto` (`com.ditchoom.buffer.crypto`) in 6.x | `buffer` (`com.ditchoom.buffer`) | `buffer-secure` (alpha-only, never on Central) is folded into `buffer`; `com.ditchoom.buffer.crypto.SecureBuffer` → `com.ditchoom.buffer.SecureBuffer`; `BufferFactory.secure()` is `import com.ditchoom.buffer.secure`; `buffer-crypto` depends on `buffer` as before |
| `Parcelable` | `buffer` | removed | `PlatformBuffer` is no longer `Parcelable`; on Android `JvmBuffer` is an `android.os.Parcelable` |
| `buffer-flow` | 6.x and 7.0.0-alpha01/02 | retired | not released at 7.0; those versions stay on Maven Central |
| (new) `buffer-text` | | | non-UTF-8 charsets, `readLine`, decimal parsing |
| (new) `buffer-bom` | | | `platform("com.ditchoom:buffer-bom:<version>")` pins every module to one version |

Use the BOM so the modules cannot drift apart:

```kotlin
dependencies {
    implementation(platform("com.ditchoom:buffer-bom:<version>"))
    implementation("com.ditchoom:buffer")
    implementation("com.ditchoom:buffer-pool")
}
```

#### Derived members are extensions (#441)

Members that can be written in terms of other members are now extension functions in `com.ditchoom.buffer`
(`readString`, `writeString`, `readText`, `writeText`, `indexOf`, `toReadBuffer`, the duplicate unsigned spellings).
Source that calls them keeps compiling after an import; code that overrides them on a `PlatformBuffer`
implementation must delete the override.

#### UTF-8 and charsets split (#442)

`buffer` handles UTF-8 only, so the charset argument goes away there. Any other charset, plus `readLine`,
`readSignedInt`, `readDecimalAsLong` and `readFixedDecimalTenths`, moved to `buffer-text` in `com.ditchoom.buffer.text`.

| 6.x | 7.0 |
|---|---|
| `readString(length)`, `readString(length, Charset.UTF8)` | `readString(length)` (`com.ditchoom.buffer.readString`) |
| `readString(length, charset)` with another charset | `com.ditchoom.buffer.text.readString` (add `buffer-text`) |
| `writeString(text)`, `writeString(text, Charset.UTF8)` | `writeString(text)` |
| `writeString(text, charset)` with another charset | `com.ditchoom.buffer.text.writeString` (add `buffer-text`) |
| `String.toReadBuffer(Charset = UTF8, factory)` | `String.toReadBuffer(factory)`; other charsets in `buffer-text` |
| `ReadBuffer.indexOf(text, Charset = UTF8)` | `indexOf(text)`; other charsets in `buffer-text` |
| `readLine()`, `readSignedInt(...)`, `readDecimalAsLong(...)`, `readFixedDecimalTenths(...)` | same names, package `com.ditchoom.buffer.text` |

#### Removed 6.x deprecations (#438)

Every deprecation of the 6.x line is gone: the `WriteBuffer.write(x)` overloads and `writeUtf8`,
`ReadBuffer.readUtf8` and `readUtf8Line`, `allocateNative`, `allocateShared`, `configureWasmMemory(Int)`,
`CharSequence.maxBufferSize` and `utf8Length`, and the `HardwareAlgorithm` / `HardwareKeySpec` typealiases.
Use the non-deprecated replacements the 6.x messages named.

#### `PlatformBuffer.unwrap()` removed

`unwrap()` peeled one wrapper layer and needed a cast to `PlatformBuffer` first, so it broke on wrappers that are
not one. Call `ReadBuffer.unwrapFully()` (`com.ditchoom.buffer.unwrapFully`) for the concrete buffer, or the
`nativeMemoryAccess` / `managedMemoryAccess` extensions for interface-based dispatch.

Your own wrapper (`class X(inner: PlatformBuffer) : PlatformBuffer by inner`) used to forward `unwrap()` for free. Now it
looks opaque to `unwrapFully()`, so native code copies or refuses it. Implement the public `BufferWrapper` interface
on it and return the inner buffer from `wrapped()`; `unwrapFully()` then follows it, through chains of wrappers.

#### `buffer-flow` retired

`buffer-flow` (`Connection`, `ByteStream`, the flow operators) is not part of 7.0. Depend on 6.x if you still need it.

### `ChainedWriteBuffer.seal()` and `encodeToChain` give `ByteSegments`

A sealed chain is now a `ByteSegments` (`com.ditchoom.buffer.pool`): a value class over a handle, not an object per
seal. `seal()` returns `ChainSeal.Fits(segments)`, the chain is empty and writable again afterwards, and the caller
owns the segments: `forEachRun { }` lends each contiguous run, `share()` takes another reference, `close()` returns the
runs to their pool. A stale handle throws `SegmentsGone`. A fresh `ChainedWriteBuffer` draws from `BufferPool.io`.
`encodeToChain` / `EncodedChain` are replaced by `encodeToSegments`; `Encoded` holds a `ByteSegments`.

| v6 | v7 |
|----|----|
| `chain.seal()` : `ChainSeal.Fits(chain)` or `SealedTooLarge` | `chain.seal()` : `ChainSeal.Fits(segments)` |
| `sealed.forEachLink { }`, `buffers()` | `segments.forEachRun { }` |
| `sealed.copyTo(...)`, `runCount`, `endValue` | removed; copy with `forEachRun`, count with `ByteSegments.runCountOf()` |
| `ChainStateException.SealedChain` / `NotSealed` / `SealedTooLarge`, `Phase.Sealed` | removed: the chain never stays sealed |
| `encoder.encodeToChain(value)` : `EncodedChain` | `encoder.encodeToSegments(value)` : `ByteSegments` |
| `BufferPool.clear()` (tests, bridges) | `BufferPool.trim()` |

Every encode now draws its links from `BufferPool.io` (64 KiB native runs), not from a private pool of 8 KiB links, so
a transport can hand the runs to the OS as they are. A value that is **held**, which is what `encodeOwned` and
`prepare` return (a retransmit queue, for one), is copied once at seal when it is 4 KiB or less
(`HELD_COMPACT_BELOW`): it moves into the smallest of four small classes of `BufferPool.io` (256 B, 1 KiB, 4 KiB,
16 KiB; a `ChainedWriteBuffer` built with a larger `compactBelow` reaches the bigger ones) and the 64 KiB run goes back
at once, so a held value costs at most four times its size instead of a whole run. `encodeToSegments` is for a value
that is sent at once and does not compact. Code that counted 8 KiB links should count bytes or runs (`ByteSegments.retainedBytesOf()`,
`runCountOf()`).

### `StreamProcessor`: one ingress, and transforms are not processors

`StreamProcessor` (and `SuspendingStreamProcessor`) has exactly one way in, `append(segments: ByteSegments)`. The member `append(chunk: ReadBuffer)` is gone; `append(chunk)` is now an extension function (`SegmentSink.append(chunk)`), so it cannot be overridden and a wrapper cannot forward one ingress past a rule it keeps for the other. Add `import com.ditchoom.buffer.stream.append` where you call it; the call itself does not change and allocates nothing (the chunk becomes a one-run `ByteSegments`).

`TransformSpec` (`wrapSync`/`wrapSuspending`) is replaced by `StreamTransform`, a function from where the output goes to where the input comes in. It composes (`a then b`) and holds no processor, so nothing wraps a `StreamProcessor` by delegation any more.

```kotlin
// before
val processor = StreamProcessor.builder(pool).addTransform(MySpec()).build()
class Mine(inner: StreamProcessor) : StreamProcessor by inner { /* had to override both append methods */ }

// after
import com.ditchoom.buffer.stream.append

val processor = StreamProcessor.builder(pool).transform(MyTransform).build()   // or StreamProcessor.create(pool, transform = t)
val stage = StreamTransform.of { next -> object : SegmentSink { /* append(segments), finish(), release() */ } }
val checked = StreamTransform.observing { run -> crc.update(run) } then StreamTransform.decompression(Gzip)
```

`StreamProcessorBuilder.addTransform(TransformSpec)` is `transform(StreamTransform)`; transforms run in the order added (the old doc said "first added = outermost", which put the last added first). `appendRunsAsChunks` is removed: it was the default body of the second ingress.

### `Codec.wireSize(value)` is gone: `wireSize(value, context)` is the only per-value size

`Codec` no longer declares the one-argument `wireSize(value)`. The type's range is the property
`Codec.wireSize`; the size of one value is `Encoder.wireSize(value, context)`, and for a codec it defaults
to that range. A hand-written codec that overrode the one-argument form overrides the two-argument form
instead, and a caller passes a context (`EncodeContext.Empty` when it has none).

**Before**

```kotlin
override fun wireSize(value: Int): WireSize = WireSize.exact((1 + 8 * value).bytes)
val size = codec.wireSize(value)
```

**After**

```kotlin
override fun wireSize(value: Int, context: EncodeContext): WireSize = WireSize.exact((1 + 8 * value).bytes)
val size = codec.wireSize(value, EncodeContext.Empty)
```

### One text name: `readString` / `writeString` are gone, `readText` / `writeText` replace them

`ReadBuffer.readString(length)` and `WriteBuffer.writeString(text)` (in `buffer`) and `readString(length, charset)` /
`writeString(text, charset)` (in `buffer-text`) are deleted, with no deprecation cycle. Each has one successor:

| Before | After |
|---|---|
| `buffer.readString(n)` | `buffer.readText(n)` |
| `buffer.writeString(s)` | `buffer.writeText(s)` |
| `buffer.readString(n, Charset.ISOLatin1)` | `buffer.readText(n, Charset.ISOLatin1)` (`com.ditchoom.buffer.text`) |
| `buffer.writeString(s, Charset.UTF16LittleEndian)` | `buffer.writeText(s, Charset.UTF16LittleEndian)` (`com.ditchoom.buffer.text`) |
| a throwing UTF-8 read | `buffer.readText(n, Utf8.Strict)` (or `Utf8.Checked` for a result instead of an exception) |

**The default is strict.** `writeText(text)` is `writeText(text, Utf8.Strict)` and `readText(length)` is `readText(length, Utf8.Strict)`:
ill-formed input throws `MalformedTextException` on every platform and leaves the position where it was (nothing written, nothing consumed).
Substituting U+FFFD (or a custom replacement) is opt-in through a policy: `writeText(text, Utf8.Lenient)` / `readText(length, Utf8.Lenient)`.
`text.utf8Size()` is the size of the plain `writeText` (it throws where the write would); `Utf8.Lenient.size(text)` is the size of a lenient write.

**Decode once after one check (new in 7.0).** Bytes a validator already accepted need no second check on the way to a `String`. `Utf8Checked.of(buffer, offset, length)` (or a `Utf8Checker` fed piece by piece, then `checker.proof()`) returns a `Utf8Check`: `Valid(proof)`, `Malformed(at)` or
`Incomplete(at)`. The `Utf8Checked` proof is a value class only the validator can make (`Utf8Checked.Empty` is the proof for no bytes); `buffer.readText(proof)`
decodes those bytes with no validation and no U+FFFD scan, and returns what `readText(proof.byteCount, Utf8.Lenient)` returns. A protocol that validates text as it
arrives (WebSocket, MQTT) swaps its `Utf8.Lenient` decode for it. On the JVM, 64 KiB: ASCII at parity, CJK about 45% faster, emoji 30-40% faster, heap and direct alike.
The bytes must not change between the check and the decode. Additive: `Utf8.Lenient`, `Strict` and `Checked` are unchanged.
**Behaviour that differs from the names they replace**, so check call sites that relied on the old one:

- `readString` threw on malformed UTF-8 on the JVM (`CharacterCodingException`) and substituted on the other platforms. `readText(length)`
  throws `MalformedTextException.IllFormedBytes` everywhere. A reader that wants the old non-JVM behaviour uses `readText(length, Utf8.Lenient)`.
- `writeString` threw on an unpaired surrogate on the JVM (`MalformedInputException`) and wrote U+FFFD on the other platforms. `writeText(text)`
  throws `MalformedTextException.UnpairedSurrogate` everywhere; `writeText(text, Utf8.Lenient)` writes U+FFFD, the same bytes on every platform.
- The return types are the same (`String` / `WriteBuffer`). The charset forms in `buffer-text` throw on malformed input in every charset, UTF-8
  included (`readText(length, Charset.UTF8)` is `readText(length, Utf8.Strict)`).
- **Codecs.** A generated codec reads and writes its String fields with the policy of the context it is called with: `context[TextPolicyKey]`,
  `Utf8.Strict` when the context sets none. A protocol that must tolerate ill-formed text sets it once, `context.with(TextPolicyKey, Utf8.Lenient)`;
  `@UseTextPolicy` on a field or message still pins one policy at compile time and wins over the context. Hand-written codecs call
  `context.textPolicy()`. Wire-size bounds are the same under every policy.

The rename is mechanical: `scripts/migrate/text-rename-migrate.py [--dry-run] [--list] --root <repo>` renames every call and import in the files
that use this library's names and prints the files it leaves to you (a file that also imports kotlinx.io's or okio's `writeString`, or declares
its own `readString`, such as socket's `Reader`) and the call sites that need a strictness decision (`STRICT-REVIEW`). Run it once per repository; a second run changes nothing.

### Apple: the 32-bit watchOS device target and the Intel targets are gone

**`watchosArm64` (arm64_32).** It is no longer built or published. Apple Watch Series 4 to 8 and SE devices are not supported; Series 9 and later and Ultra 2 (`watchosDeviceArm64`) and the `watchosSimulatorArm64` simulator are. An app that still builds for `watchosArm64` must drop that target or stay on the previous release.

**`macosX64`, `tvosX64`, `watchosX64`.** Kotlin 2.5.0 drops these Intel Apple targets, so this release does not publish them. A Kotlin Multiplatform build that still declares one of them fails to resolve `com.ditchoom:buffer` for it: remove the target (an Intel Mac runs the JVM artifacts) or stay on the previous release. `iosX64`, the Intel iOS simulator, is still built.

### `BufferPool.io`: size classes

`BufferPool.io.acquire(size)` no longer returns a whole 64 KiB run for every request up to 64 KiB. It takes the smallest class that holds the request: 4 KiB or 16 KiB (never below a 2 KiB floor, so a 2 KiB connection buffer is a 4 KiB slice, not 64 KiB), a 64 KiB run, or a new class of 128 KiB runs for a request up to 128 KiB (a read adapted past one run used to be a standalone native allocation freed after every read). Nothing to change in code that only acquires and releases: `capacity` is at least the request, as it always was, but do not rely on it being 64 KiB. Code that needs to ask "is this buffer a run of the shared io pool" (a test, a transport deciding whether to copy) uses `ReadBuffer.isPooledIoRun()`; `unwrapFully() !== buffer` mislabels a run, which is itself a wrapper.

### Codec Gradle plugin id

The plugin id changed: `com.ditchoom.buffer.codec-schema` → `com.ditchoom.buffer.codec`. The `buffer-codec-schema` artifact keeps its name.

### v7 checklist

- [ ] Rename `peekFrameSize` to `frameSize` and return `FrameSize` instead of `PeekResult`
- [ ] Add `FrameDetector` to every hand-written codec that frames a stream; drop `NoFraming` overrides
- [ ] Replace `when (val peek = codec.peekFrameSize(stream))` loops with `readFrame` or `frameSize(stream).fold(...)`
- [ ] Replace `VariableLengthCodec.peekValue` with `frameSize` + `peekInteger`
- [ ] Add `buffer-pool`, `buffer-text` where you used pools or non-UTF-8 charsets; prefer `buffer-bom`
- [ ] Replace `unwrap()` with `unwrapFully()`, and implement `BufferWrapper` on your own `PlatformBuffer` wrappers; drop the charset argument for UTF-8
- [ ] Remove use of `buffer-flow`
- [ ] Change `import com.ditchoom.buffer.crypto.SecureBuffer` / `.secure` / `.toSecureBuffer` to `com.ditchoom.buffer.SecureBuffer` / `com.ditchoom.buffer.secure` / `com.ditchoom.buffer.toSecureBuffer`; `buffer-secure` no longer exists
- [ ] Rename the codec Gradle plugin id `com.ditchoom.buffer.codec-schema` → `com.ditchoom.buffer.codec` (the `buffer-codec-schema` artifact keeps its name)
- [ ] Replace `encodeToChain` / `ChainedWriteBuffer` sealed-chain reads (`forEachLink`, `buffers()`, `copyTo`) with `encodeToSegments` / `ByteSegments.forEachRun`, and `close()` the segments
- [ ] `StreamProcessor`: import `com.ditchoom.buffer.stream.append` for chunk appends; replace `TransformSpec` / `addTransform` with `StreamTransform` / `transform`; replace `StreamProcessor by inner` wrappers with a `StreamTransform`
- [ ] Move one-argument `wireSize(value)` overrides to `wireSize(value, context)`; pass a context to callers
- [ ] Rename `readString` / `writeString` to `readText` / `writeText` (`scripts/migrate/text-rename-migrate.py`); use `Utf8.Lenient` only where ill-formed text must be repaired, and `context.with(TextPolicyKey, ...)` to set that for a whole protocol
- [ ] Drop `macosX64`, `tvosX64`, `watchosX64` and `watchosArm64` from your own targets if they depend on this library
- [ ] Pass `ByteCount` wherever a size, capacity or limit is configured: `allocate(1024.bytes)`, `BufferPool(defaultBufferSize = 8.KiB)`

---

## v5 → v6 {#v5-v6}

v6 reshapes the `buffer-flow` byte layer. The single `ByteStream` interface — with
its `read(timeout: Duration = 15.seconds)` / `write(buffer, timeout = 15.seconds)`
defaulted-parameter shape — splits into a `ByteSource` / `ByteSink` / `ByteStream`
trichotomy, mirroring the existing typed `Receiver` / `Sender` / `Connection` layer.
Deadlines move off defaulted parameters onto an injected `readPolicy` / `writePolicy`
**val**, which (unlike a default parameter value) can be overridden per implementation
— this is what makes it possible for a persistent stream to opt out of an inherited
timeout instead of silently hanging or truncating. The typed-message layer
(`Connection`, `Sender`, `Receiver`) is unchanged. The `buffer` and `buffer-codec`
modules have no breaking changes in v6.

If you don't implement or consume `ByteStream` directly (e.g. you only use
`buffer`/`buffer-codec`), there is nothing to migrate.

### `ByteStream` splits into `ByteSource` / `ByteSink` / `ByteStream`

**Before (v5)**

```kotlin
interface ByteStream {
    val isOpen: Boolean

    suspend fun read(timeout: Duration = 15.seconds): ReadResult

    suspend fun write(
        buffer: ReadBuffer,
        timeout: Duration = 15.seconds,
    ): BytesWritten

    suspend fun writeGathered(
        buffers: List<ReadBuffer>,
        timeout: Duration = 15.seconds,
    ): BytesWritten

    suspend fun close()
}
```

**After (v6)**

```kotlin
interface ByteSource {
    val isOpen: Boolean
    val readPolicy: ReadPolicy
    suspend fun read(deadline: Duration): ReadResult
    suspend fun read(): ReadResult = read(readPolicy.toDeadline())
}

interface ByteSink {
    val isOpen: Boolean
    val writePolicy: WritePolicy
    suspend fun write(buffer: ReadBuffer, deadline: Duration): BytesWritten
    suspend fun write(buffer: ReadBuffer): BytesWritten = write(buffer, writePolicy.toDeadline())
    suspend fun writeGathered(buffers: List<ReadBuffer>, deadline: Duration): BytesWritten
    suspend fun writeGathered(buffers: List<ReadBuffer>): BytesWritten =
        writeGathered(buffers, writePolicy.toDeadline())
    suspend fun close() {} // send-side FIN; defaults to a no-op
}

interface ByteStream : ByteSource, ByteSink {
    override suspend fun close() // re-abstracted: closes the whole stream
}
```

A type that only reads implements `ByteSource`; a type that only writes implements
`ByteSink`; a full-duplex transport implements `ByteStream` (which is both). If your
implementation was a full-duplex `ByteStream`, implement `ByteStream` and supply
`readPolicy` / `writePolicy` — the shape of your `read`/`write` bodies is otherwise
unchanged, just renamed from `timeout` to `deadline` and no longer defaulted.

### Deadlines move to `readPolicy` / `writePolicy`

The `timeout: Duration = 15.seconds` default parameter is gone. Every `ByteSource` now
carries a `readPolicy: ReadPolicy` val, and every `ByteSink` a `writePolicy: WritePolicy`
val; the no-argument `read()` / `write()` overloads consult the policy instead of a
hardcoded default.

```kotlin
sealed interface ReadPolicy {
    data class Bounded(val deadline: Duration) : ReadPolicy
    data object UntilClosed : ReadPolicy // no timeout; liveness via transport idle-timeout
}

sealed interface WritePolicy {
    data class Bounded(val deadline: Duration) : WritePolicy
    data object UntilClosed : WritePolicy
}
```

**Before (v5)** — a persistent stream had no way to opt out of the inherited 15s
default without every call site remembering to pass a longer timeout:

```kotlin
class MyPersistentStream : ByteStream {
    override suspend fun read(timeout: Duration): ReadResult = ...
}
```

**After (v6)** — override the policy once, on the type:

```kotlin
class MyPersistentStream : ByteStream {
    override val readPolicy = ReadPolicy.UntilClosed
    override val writePolicy = WritePolicy.Bounded(15.seconds)
    override suspend fun read(deadline: Duration): ReadResult = ...
    override suspend fun write(buffer: ReadBuffer, deadline: Duration): BytesWritten = ...
}
```

**Why**: a default parameter value can't be overridden per subtype, so a caller that
forgot to pass a longer timeout would silently inherit 15 seconds even on a stream that
should never time out. Moving the deadline onto an overridable `val` makes that
footgun structurally impossible.

### `HalfCloseable` and `Resettable` — new mixins

Two capability interfaces are new in v6, factored out of what used to be ad hoc,
transport-specific methods:

- `HalfCloseable : ByteStream` adds `suspend fun shutdownSend()` — finishes the send
  side (e.g. a QUIC FIN) while leaving the read side open, for the half-close that
  HTTP/3 request/response needs.
- `Resettable` adds `suspend fun reset(errorCode: Long)` — an abrupt abort with an
  application error code (QUIC `RESET_STREAM`/`STOP_SENDING`), as opposed to the
  graceful FIN of `close()`. It's deliberately **not** a `ByteStream` — mix it onto
  whichever direction actually exists (`ByteSink, Resettable` for a send-only stream,
  `ByteSource, Resettable` for receive-only).

If you previously hand-rolled half-close or reset support on a custom `ByteStream`
implementation, implement these interfaces instead so protocol layers above you can
detect the capability via `is HalfCloseable` / `is Resettable`.

### `Sender.close()` / `Sender.id`

`Sender` gained a default-bodied `suspend fun close()` (mirroring `ByteSink.close()`)
so a send-only typed sender can announce end-of-send, and a `Sender.id` mirroring
`Connection.id`. No action needed unless you want to opt into signaling FIN from a
unidirectional `Sender`.

### v6 checklist

- [ ] Replace custom `ByteStream` implementations that are receive-only with `ByteSource`, send-only with `ByteSink`
- [ ] Add `readPolicy` / `writePolicy` vals to any type implementing `ByteSource` / `ByteSink` / `ByteStream`
- [ ] Rename `timeout` parameters to `deadline`; drop the `15.seconds` default (call `read()`/`write()` with no args to use the policy instead)
- [ ] Adopt `HalfCloseable` / `Resettable` instead of any hand-rolled half-close or reset logic
- [ ] No changes needed in `buffer` or `buffer-codec` consumers

---

## v4 → v5 {#v4-v5}

v5 reworks the `buffer-codec` framing API and unifies buffer bounds-checking across
platforms. The codec changes are **source-breaking** for code that consumed
`buffer-codec` 4.2.x. The core `buffer` module has no breaking API changes — only new
portable behavior (see [Portable overflow exceptions](#portable-exceptions)).

If you do not use `buffer-codec`, the only thing to know is that
`BufferOverflowException` / `BufferUnderflowException` are now common types you can
`catch` in `commonMain`.

### Codec quick reference

| v4 (old) | v5 (new) |
|----------|----------|
| `Codec<T>` (single interface) | `Codec<T>` = `Encoder<in T>` + `Decoder<out T>` + `FrameDetector` |
| `fun sizeOf(value): SizeEstimate` | `fun wireSize(value, context): WireSize` |
| `SizeEstimate.Exact` / `.UnableToPrecalculate` | `WireSize.exact(bytes)` / `WireSize.atLeast(0.bytes)` (or an honest range) |
| `PeekResult` in `com.ditchoom.buffer.stream` | `PeekResult` in `com.ditchoom.buffer.codec` |
| `PeekResult.Size(n)` | `PeekResult.Complete(n)` |
| `CodecContext.Key<T>` | `DecodeKey<T>` / `EncodeKey<T>` / `CodecKey<T>` |
| `@WhenTrue` | `@When` |
| `context.getOrDefault(key, default)` | `context[key] ?: default` |

### `Codec` split into directional interfaces

`Codec<T>` is now the intersection of three interfaces — `Encoder<in T>`,
`Decoder<out T>`, and `FrameDetector`. A type that declares `Codec<T>` and implements
`encode` / `decode` keeps compiling unchanged. The benefit: send-only or receive-only
code can now depend on just `Encoder<T>` or `Decoder<T>` instead of the full codec.

### `sizeOf` → `wireSize`

`Encoder.sizeOf` is replaced by `Encoder.wireSize`, and the `SizeEstimate` sealed type
is removed.

**Before (v4)**

```kotlin
override fun sizeOf(value: MyMessage): SizeEstimate =
    SizeEstimate.Exact(4 + value.payload.length)
```

**After (v5)**

```kotlin
override fun wireSize(value: MyMessage, context: EncodeContext): WireSize =
    WireSize.exact(4 + value.payload.length)
```

Return `WireSize.exact(n)` for fixed-size codecs. For variable-length codecs that
cannot precompute the size, state what you know as a range (`WireSize.atMost`, `between`, `atLeast`) —
the framework encodes into pooled links and back-patches length prefixes afterward (a range
replaces `SizeEstimate.UnableToPrecalculate`). Generated codecs compose their range from their
fields; a generated codec whose range has a maximum is a `BoundedCodec`.

### `PeekResult` moved and reshaped

`PeekResult` moved from `com.ditchoom.buffer.stream` to `com.ditchoom.buffer.codec`,
and its variants changed:

- `PeekResult.Size(n)` → `PeekResult.Complete(n)`
- `NeedsMoreData` — unchanged
- `NoFraming` — new. A codec at a streaming boundary that cannot frame now fails
  loudly at startup instead of silently hanging the receive loop.

Update the import and replace any `PeekResult.Size(n)` with `PeekResult.Complete(n)`.

### Context keys are now directional

The single nested `CodecContext.Key<T>` is split into `DecodeKey<T>`, `EncodeKey<T>`,
and `CodecKey<T>` (the last extends both). `DecodeContext.with` / `EncodeContext.with`
take the matching directional key.

**Before (v4)**

```kotlin
object MaxSizeKey : CodecContext.Key<Int>
```

**After (v5)**

```kotlin
// readable during decode only
object MaxSizeKey : DecodeKey<Int>

// available to both directions
object AllocatorKey : CodecKey<BufferFactory>
```

### `@WhenTrue` → `@When`

Renamed; semantics unchanged. Rename the annotation at every use site.

### `@WireOrder` now overrides buffer byte order

A field annotated `@WireOrder(Endianness.Little)` is now encoded/decoded little-endian
**regardless** of the `ReadBuffer`/`WriteBuffer` byte order. Previously the buffer's
`byteOrder` could leak through for some scalar shapes (issue #154). If you compensated
for the old bug by flipping `byteOrder` globally, that workaround will now
double-correct — remove it.

### `getOrDefault` removed

`DecodeContext.getOrDefault` / `EncodeContext.getOrDefault` are removed. Use
`context[key] ?: default` at the call site.

### `buffer-flow` bridge API removed

The unused bridge API is gone: `Connection.asByteStream`, `ByteStream.asCodecConnection`,
`ByteStream.asFramedCodecConnection`, `Sender.contramap`, `Receiver.map`,
`Receiver.mapNotNull`, and `Connection.map`. The dual-direction
`Connection.mapNotNull(encode, decode)` used for protocol layering is **retained** —
see the 6.x docs (`buffer-flow` is retired at 7.0).

### Portable overflow / underflow exceptions {#portable-exceptions}

`BufferOverflowException` / `BufferUnderflowException` are now common `expect class`
types. On JVM/Android the actuals still subclass `java.nio.BufferOverflowException` /
`java.nio.BufferUnderflowException`, so existing `catch (e: java.nio.BufferOverflowException)`
keeps matching. Non-JVM targets previously threw platform-native exceptions (or, on
Apple/Linux native, segfaulted on overflow) — they now throw the common type.
`commonMain` code can now portably `catch (e: BufferOverflowException)`. No migration
needed; this change is strictly additive.

### v5 checklist

- [ ] Implement `wireSize` instead of `sizeOf`; replace `SizeEstimate` with `WireSize`
- [ ] Update `PeekResult` import to `com.ditchoom.buffer.codec`; `Size(n)` → `Complete(n)`
- [ ] Replace `CodecContext.Key<T>` with `DecodeKey` / `EncodeKey` / `CodecKey`
- [ ] Rename `@WhenTrue` → `@When`
- [ ] Remove any global `byteOrder` workaround for `@WireOrder` fields
- [ ] Replace `context.getOrDefault(key, default)` → `context[key] ?: default`
- [ ] Remove use of deleted `buffer-flow` bridge functions

---

## v3 → v4

The v4 release modernizes the API around three themes: **factory-based allocation**, **deterministic memory management**, and **zero-copy platform interop**.

## Why v4?

The v3 API grew organically and accumulated design debt:

- **`AllocationZone` enum** couldn't be extended — adding a new allocation strategy required modifying the library itself
- **`Buffer` interface** sat between `ReadBuffer`/`WriteBuffer` and `PlatformBuffer` but added no value — just noise in the type hierarchy
- **`ScopedBuffer`** mixed coroutine concerns (suspend closeable) with buffer lifecycle, making it hard to use in non-coroutine code
- **No deterministic cleanup** — JVM direct buffers relied on GC finalization, causing OOM under allocation pressure

v4 fixes all of these with a cleaner, more composable API.

## Quick Reference

| v3 (old) | v4 (new) |
|----------|----------|
| `AllocationZone.Direct` | `BufferFactory.Default` |
| `AllocationZone.Heap` | `BufferFactory.managed()` |
| `AllocationZone.SharedMemory` | `BufferFactory.shared()` |
| `PlatformBuffer.allocate(size, zone)` | `BufferFactory.Default.allocate(size)` |
| `PlatformBuffer.allocate(size, AllocationZone.Heap)` | `BufferFactory.managed().allocate(size)` |
| `Buffer` interface | Removed — use `PlatformBuffer` |
| `ScopedBuffer` / `SuspendCloseable` | `CloseableBuffer` with `.use {}` |
| `buffer as? DirectJvmBuffer` | `buffer.nativeMemoryAccess` / `buffer.unwrapFully()` |
| Manual `ByteBuffer.allocateDirect()` | `BufferFactory.deterministic().allocate()` |

## Allocation

### Before (v3)

```kotlin
// Direct memory
val buf = PlatformBuffer.allocate(1024.bytes, AllocationZone.Direct)

// Heap memory
val buf = PlatformBuffer.allocate(1024.bytes, AllocationZone.Heap)

// Shared memory (Android IPC)
val buf = PlatformBuffer.allocate(1024.bytes, AllocationZone.SharedMemory)

// Custom zone (rare)
val buf = PlatformBuffer.allocate(1024.bytes, object : AllocationZone.Custom {
    override fun allocate(size: Int): PlatformBuffer = ...
})
```

### After (v4)

```kotlin
// Direct/native memory (platform-optimal default)
val buf = BufferFactory.Default.allocate(1024.bytes)

// Heap memory
val buf = BufferFactory.managed().allocate(1024.bytes)

// Shared memory (Android IPC)
val buf = BufferFactory.shared().allocate(1024.bytes)

// Custom factory — just implement the interface
class MyFactory : BufferFactory {
    override fun allocate(size: Int, byteOrder: ByteOrder) = ...
}
```

**Why**: `BufferFactory` is an interface, not an enum. You can implement it, compose it (`.withPooling(pool)`), and pass it around as a dependency.

## Buffer Interface Removal

### Before (v3)

```kotlin
// Buffer interface existed between ReadBuffer/WriteBuffer and PlatformBuffer
fun process(buffer: Buffer) { ... }
```

### After (v4)

```kotlin
// Use PlatformBuffer directly, or ReadBuffer/WriteBuffer for read/write-only access
fun process(buffer: PlatformBuffer) { ... }
fun readFrom(buffer: ReadBuffer) { ... }
fun writeTo(buffer: WriteBuffer) { ... }
```

**Why**: The `Buffer` interface added no methods beyond what `ReadBuffer` + `WriteBuffer` already provided. Removing it simplifies the type hierarchy.

## Deterministic Memory

### Before (v3)

```kotlin
// No built-in deterministic cleanup — relied on GC
val buf = PlatformBuffer.allocate(1024.bytes, AllocationZone.Direct)
// Hope the GC collects it before OOM...
```

### After (v4)

```kotlin
// Explicit cleanup with CloseableBuffer
val buf = BufferFactory.deterministic().allocate(1024.bytes)
buf.use {
    it.writeInt(42)
    it.resetForRead()
    it.readInt()
} // Memory freed here, guaranteed

// Multiple buffers each get their own deterministic lifetime
BufferFactory.deterministic().allocate(4096.bytes).use { a ->
    BufferFactory.deterministic().allocate(8192.bytes).use { b ->
        // ... use buffers ...
    } // b freed here
} // a freed here
```

**Why**: High-throughput I/O code (network servers, file processing) can't afford to wait for GC finalization of direct ByteBuffers. `CloseableBuffer` gives you C++-style RAII with Kotlin's `.use {}`.

## Platform Interop (NativeData)

### Before (v3)

```kotlin
// Casting and platform checks
val jvmBuf = buffer as? DirectJvmBuffer
val byteBuffer: ByteBuffer = jvmBuf?.byteBuffer ?: ...
```

### After (v4)

```kotlin
// Uniform API across all platforms
val nativeData = buffer.toNativeData()       // Read-only native handle
val mutableData = buffer.toMutableNativeData() // Mutable native handle
val bytes = buffer.toByteArray()             // Managed memory (ByteArray)

// Platform-specific access through the wrapper
val byteBuffer: ByteBuffer = nativeData.byteBuffer     // JVM/Android
val nsData: NSData = nativeData.nsData                  // Apple
val arrayBuffer: ArrayBuffer = nativeData.arrayBuffer   // JS
val linearBuffer: LinearBuffer = nativeData.linearBuffer // WASM
val nativeBuffer: NativeBuffer = nativeData.nativeBuffer // Linux
```

**Why**: The old approach required knowing the concrete buffer type. `toNativeData()` works on any buffer — if it's already native memory, it's zero-copy; if not, it copies once. No casting, no platform checks in your code.

## ScopedBuffer / SuspendCloseable

### Before (v3)

```kotlin
// SuspendCloseable required coroutine context
suspend fun process() {
    val scoped = ScopedBuffer.allocate(1024.bytes)
    try {
        // ... use buffer ...
    } finally {
        scoped.close() // suspend function
    }
}
```

### After (v4)

```kotlin
// CloseableBuffer works anywhere — no coroutines required
fun process() {
    BufferFactory.deterministic().allocate(1024.bytes).use { buffer ->
        buffer.writeInt(42)
        buffer.resetForRead()
        buffer.readInt()
    }
}
```

**Why**: Tying buffer lifecycle to coroutines was unnecessary. Most buffer usage is synchronous. `CloseableBuffer` uses Kotlin's standard `Closeable` pattern.

## Buffer Pooling

### Before (v3)

No built-in pooling — you had to roll your own or use a third-party pool.

### After (v4)

```kotlin
// Built-in high-performance pool
val pool = BufferPool(threadingMode = ThreadingMode.SingleThreaded, defaultBufferSize = 8192)
// Or: val pool = createBufferPool(defaultBufferSize = 8192)

pool.withBuffer(1024) { buffer ->
    buffer.writeInt(42)
    // buffer automatically returned to pool
}

// Or compose with any factory
val pooledFactory = BufferFactory.Default.withPooling(pool)
val buf = pooledFactory.allocate(1024.bytes) // From pool if available
```

## Search and Comparison

New in v4 — no migration needed, just start using:

```kotlin
// Find values in buffers (SIMD-accelerated on native)
val pos = buffer.indexOf(0x42.toByte())
val pos = buffer.indexOf("needle")
val pos = buffer.indexOf(otherBuffer)

// Compare buffers
buffer1.contentEquals(buffer2)
val diffAt = buffer1.mismatch(buffer2)

// Fill and mask
buffer.fill(0x00.toByte())
buffer.xorMask(0x12345678) // WebSocket frame masking
```

## Wrapper Transparency

If you have code that casts buffers to platform types, update it:

### Before (v3)

```kotlin
// Fragile — breaks on wrapped buffers
val direct = (buffer as? PlatformBuffer)?.unwrap() ?: buffer
if (direct is DirectJvmBuffer) { ... }
```

### After (v4)

```kotlin
// Safe — works through any number of wrapper layers
val actual = buffer.unwrapFully()
if (actual is DirectJvmBuffer) { ... }

// Or use the extension properties (recommended)
val nma = buffer.nativeMemoryAccess   // NativeMemoryAccess?
val mma = buffer.managedMemoryAccess  // ManagedMemoryAccess?
```

## Checklist

- [ ] Replace `AllocationZone.Direct` → `BufferFactory.Default`
- [ ] Replace `AllocationZone.Heap` → `BufferFactory.managed()`
- [ ] Replace `AllocationZone.SharedMemory` → `BufferFactory.shared()`
- [ ] Replace `PlatformBuffer.allocate(size, zone)` → `factory.allocate(size)`
- [ ] Remove `Buffer` interface usage → use `PlatformBuffer`, `ReadBuffer`, or `WriteBuffer`
- [ ] Replace `ScopedBuffer`/`SuspendCloseable` → `CloseableBuffer` + `.use {}`
- [ ] Replace platform casts → `toNativeData()` / `unwrapFully()` / `.nativeMemoryAccess`
- [ ] Consider buffer pooling for high-throughput paths
