@file:OptIn(ExperimentalWasmJsInterop::class)

package com.ditchoom.buffer.compression

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managedMemoryAccess
import com.ditchoom.buffer.nativeMemoryAccess
import kotlinx.coroutines.await
import kotlin.js.ExperimentalWasmJsInterop
import kotlin.js.Promise
import kotlin.wasm.unsafe.WebAssembly
import kotlin.wasm.unsafe.wasmMemory

// ============================================================================
// Platform detection
// ============================================================================

@JsFun("() => typeof process !== 'undefined' && process.versions != null && process.versions.node != null")
private external fun jsIsNodeJs(): Boolean

internal actual val isNodeJs: Boolean by lazy(LazyThreadSafetyMode.NONE) { jsIsNodeJs() }

// ============================================================================
// JsByteArray — wraps a JS Uint8Array as opaque JsAny
// ============================================================================

internal actual class JsByteArray(
    val ref: JsAny,
)

@JsFun("(arr) => arr.length")
private external fun jsArrayLength(arr: JsAny): Int

internal actual fun JsByteArray.byteLength(): Int = jsArrayLength(ref)

@JsFun("() => new Uint8Array(0)")
private external fun jsEmptyUint8Array(): JsAny

internal actual fun emptyJsByteArray(): JsByteArray = JsByteArray(jsEmptyUint8Array())

// ============================================================================
// ReadBuffer → JsByteArray (copy from WASM linear memory to JS Uint8Array)
// ============================================================================

@JsFun(
    """
(memory, offset, length) => {
    const src = new Uint8Array(memory.buffer, offset, length);
    const copy = new Uint8Array(length);
    copy.set(src);
    return copy;
}
""",
)
private external fun jsCopyFromWasmMemory(
    memory: WebAssembly.Memory,
    offset: Int,
    length: Int,
): JsAny

internal actual fun ReadBuffer.toJsByteArray(): JsByteArray {
    val remaining = remaining()
    if (remaining == 0) return emptyJsByteArray()
    // Single copy from WASM linear memory to a new JS Uint8Array.
    // Safe for async operations — the copy won't be invalidated by memory.grow().
    val native = nativeMemoryAccess
    if (native != null) {
        val offset = native.nativeAddress.toInt() + position()
        position(position() + remaining)
        return JsByteArray(jsCopyFromWasmMemory(wasmMemory, offset, remaining))
    }
    // Managed backing: copy straight out of the backing array, one copy rather than the two a
    // readByteArray() round-trip costs. See [stageManaged] for why a copy is unavoidable at all.
    val managed = managedMemoryAccess
    if (managed != null) {
        val start = managed.arrayOffset + position()
        position(position() + remaining)
        return stageManaged(managed.backingArray, start, remaining)
    }
    val bytes = readByteArray(remaining)
    return stageManaged(bytes, 0, bytes.size)
}

@JsFun(
    """
(memory, offset, length) => {
    return new Uint8Array(memory.buffer, offset, length);
}
""",
)
private external fun jsViewWasmMemory(
    memory: WebAssembly.Memory,
    offset: Int,
    length: Int,
): JsAny

internal actual fun ReadBuffer.toJsByteArrayView(): JsByteArray {
    val remaining = remaining()
    if (remaining == 0) return emptyJsByteArray()
    // Zero-copy view on WASM linear memory. Only safe for synchronous consumption —
    // memory.grow() would invalidate this view. Sync zlib calls (gzipSync, etc.)
    // consume the input before returning, so no Kotlin allocation can intervene.
    val native = nativeMemoryAccess
    if (native != null) {
        val offset = native.nativeAddress.toInt() + position()
        position(position() + remaining)
        return JsByteArray(jsViewWasmMemory(wasmMemory, offset, remaining))
    }
    // Non-native buffer: must copy (no linear memory to view)
    val managed = managedMemoryAccess
    if (managed != null) {
        val start = managed.arrayOffset + position()
        position(position() + remaining)
        return stageManaged(managed.backingArray, start, remaining)
    }
    val bytes = readByteArray(remaining)
    return stageManaged(bytes, 0, bytes.size)
}

/**
 * Copy [length] bytes of a Kotlin-heap [bytes] array, from [offset], into a JS `Uint8Array`.
 *
 * The copy is not avoidable, and specifically **cannot be replaced by pinning**. Kotlin/Wasm is
 * WasmGC: a `ByteArray` is a GC object living in the GC heap, which is a different address space
 * from linear memory and is not reachable through `wasmMemory.buffer`. There is no
 * `usePinned` equivalent to hand JS a stable address for it, the way Kotlin/Native can. So bytes
 * that start on the Kotlin heap have to be written into linear memory before JS can see them, and
 * the only question is how many times they get copied on the way. Going through
 * [ManagedMemoryAccess][com.ditchoom.buffer.ManagedMemoryAccess] at the call sites makes it once.
 *
 * The staging block comes from buffer's own pool, deliberately NOT from
 * `kotlin.wasm.unsafe.withScopedMemoryAllocator`. That allocator opens every top-level scope at
 * address 0 and bump-allocates upward, and cannot be told the pool exists — so staging a payload
 * through it writes across whatever the pool has already handed out. The reserve under the pool does
 * not rescue this path either: what gets staged here is caller data, so the scratch is as large as
 * the payload and no fixed constant can be sized to clear it. `LinearMemoryAllocator` hands back
 * memory the pool owns, which is the one region nothing else claims.
 */
private fun stageManaged(
    bytes: ByteArray,
    offset: Int,
    length: Int,
): JsByteArray {
    if (length == 0) return emptyJsByteArray()
    val staging = BufferFactory.Default.allocate(length.bytes)
    try {
        val address =
            checkNotNull(staging.nativeMemoryAccess) {
                "BufferFactory.Default must yield native memory on wasmJs"
            }.nativeAddress.toInt()
        staging.writeBytes(bytes, offset, length)
        return JsByteArray(jsCopyFromWasmMemory(wasmMemory, address, length))
    } finally {
        // Linear memory is not garbage collected — the staging block has to go back explicitly.
        staging.freeNativeMemory()
    }
}

// ============================================================================
// JsByteArray combine
// ============================================================================

@JsFun(
    """
(arrays, totalSize) => {
    const combined = new Uint8Array(totalSize);
    let offset = 0;
    for (let i = 0; i < arrays.length; i++) {
        combined.set(arrays[i], offset);
        offset += arrays[i].length;
    }
    return combined;
}
""",
)
private external fun jsCombineArrays(
    arrays: JsAny,
    totalSize: Int,
): JsAny

@JsFun("() => []")
private external fun jsNewArray(): JsAny

@JsFun("(arr, item) => { arr.push(item); }")
private external fun jsArrayPush(
    arr: JsAny,
    item: JsAny,
)

internal actual fun combineJsByteArrays(
    arrays: List<JsByteArray>,
    totalSize: Int,
): JsByteArray {
    val jsArr = jsNewArray()
    for (a in arrays) jsArrayPush(jsArr, a.ref)
    return JsByteArray(jsCombineArrays(jsArr, totalSize))
}

// ============================================================================
// JsByteArray → PlatformBuffer (copy from JS Uint8Array to WASM linear memory)
// ============================================================================

@JsFun(
    """
(memory, jsArray, dstOffset) => {
    const dst = new Uint8Array(memory.buffer, dstOffset, jsArray.length);
    dst.set(jsArray);
}
""",
)
private external fun jsCopyToWasmMemory(
    memory: WebAssembly.Memory,
    jsArray: JsAny,
    dstOffset: Int,
)

internal actual fun JsByteArray.toPlatformBuffer(bufferFactory: BufferFactory): ReadBuffer {
    val length = byteLength()
    if (length == 0) {
        return bufferFactory.allocate(0.bytes)
    }
    // Allocate via the provided factory (supports pool, direct, heap).
    // If the buffer has native memory access (LinearBuffer), copy JS data directly
    // into its WASM linear memory region. Single copy, no ByteArray intermediate.
    val buf = bufferFactory.allocate(length.bytes)
    val native = buf.nativeMemoryAccess
    if (native != null) {
        jsCopyToWasmMemory(wasmMemory, ref, native.nativeAddress.toInt())
        buf.position(length)
        buf.resetForRead()
    } else {
        // The caller's factory did not hand back native memory (BufferFactory.managed(), say), so
        // the JS bytes have to land somewhere addressable first. Stage that through the pool for the
        // same reason as ByteArray.toJsByteArray above — the runtime's scoped allocator must never
        // carry a payload — then bulk-copy across instead of the byte-at-a-time loop this replaced.
        val staging = BufferFactory.Default.allocate(length.bytes)
        try {
            val address =
                checkNotNull(staging.nativeMemoryAccess) {
                    "BufferFactory.Default must yield native memory on wasmJs"
                }.nativeAddress.toInt()
            jsCopyToWasmMemory(wasmMemory, ref, address)
            staging.position(length)
            staging.resetForRead()
            buf.write(staging)
        } finally {
            staging.freeNativeMemory()
        }
        buf.resetForRead()
    }
    return buf
}

// ============================================================================
// Node.js sync zlib
// ============================================================================

// Node's zlib is reached through `process.getBuiltinModule(...)` rather than a bare `require(...)`.
// As of Kotlin 2.4.20 the generated glue shadows the module-scope `require` with a stub that throws
// unless the host has set `globalThis.require`, so a top-level `require` in a @JsFun body fails at
// runtime (KT-86192). `getBuiltinModule` is the synchronous ESM-safe equivalent (Node 20.16+/22.3+);
// the `require` fallback keeps older hosts and bundler/CommonJS contexts working.
//
// The module name stays split as 'zl' + 'ib' so webpack cannot statically resolve it and pull Node's
// zlib into a browser bundle — these functions are only ever called behind a Node check.

@JsFun(
    """
(input, algorithm, level, windowBits, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = { level: level };
    if (windowBits !== 0) options.windowBits = windowBits;
    if (dictionary != null) options.dictionary = dictionary;
    switch (algorithm) {
        case 0: return zlib.deflateSync(input, options);
        case 1: return zlib.gzipSync(input, options);
        case 2: return zlib.deflateRawSync(input, options);
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
}
""",
)
private external fun jsZlibSync(
    input: JsAny,
    algorithm: Int,
    level: Int,
    windowBits: Int,
    dictionary: JsAny?,
): JsAny

internal actual fun nodeZlibSync(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits,
    dictionary: JsByteArray?,
): JsByteArray {
    val result = jsZlibSync(input.ref, algorithm.toOrdinal(), level.value, windowBits.sizeLog2, dictionary?.ref)
    return JsByteArray(result)
}

@JsFun(
    """
(input, algorithm, level, windowBits) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = { level: level, finishFlush: zlib.constants.Z_SYNC_FLUSH };
    if (windowBits !== 0) options.windowBits = windowBits;
    switch (algorithm) {
        case 0: return zlib.deflateSync(input, options);
        case 1: return zlib.gzipSync(input, options);
        case 2: return zlib.deflateRawSync(input, options);
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
}
""",
)
private external fun jsZlibSyncFlush(
    input: JsAny,
    algorithm: Int,
    level: Int,
    windowBits: Int,
): JsAny

internal actual fun nodeZlibSyncFlush(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits,
): JsByteArray = JsByteArray(jsZlibSyncFlush(input.ref, algorithm.toOrdinal(), level.value, windowBits.sizeLog2))

@JsFun(
    """
(input, algorithm, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    switch (algorithm) {
        case 0: {
            const options = {};
            if (dictionary != null) options.dictionary = dictionary;
            return zlib.inflateSync(input, options);
        }
        case 1: return zlib.gunzipSync(input);
        case 2: {
            const options = { finishFlush: zlib.constants.Z_SYNC_FLUSH };
            if (dictionary != null) options.dictionary = dictionary;
            return zlib.inflateRawSync(input, options);
        }
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
}
""",
)
private external fun jsZlibDecompressSync(
    input: JsAny,
    algorithm: Int,
    dictionary: JsAny?,
): JsAny

internal actual fun nodeZlibDecompressSync(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
    dictionary: JsByteArray?,
): JsByteArray = JsByteArray(jsZlibDecompressSync(input.ref, algorithm.toOrdinal(), dictionary?.ref))

// ============================================================================
// Browser CompressionStream / DecompressionStream
// ============================================================================

@JsFun(
    """
async (data, format) => {
    const cs = new CompressionStream(format);
    const blob = new Blob([data]);
    const stream = blob.stream().pipeThrough(cs);
    const response = new Response(stream);
    const buffer = await response.arrayBuffer();
    return new Uint8Array(buffer);
}
""",
)
private external fun jsBrowserCompress(data: JsAny, format: JsString): JsAny // Promise

internal actual suspend fun browserCompress(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
): JsByteArray {
    val format = algorithm.toBrowserFormat().toJsString()
    val result = jsBrowserCompress(input.ref, format).unsafeCast<Promise<JsAny?>>().await() as JsAny
    return JsByteArray(result)
}

@JsFun(
    """
async (data, format) => {
    const ds = new DecompressionStream(format);
    const blob = new Blob([data]);
    const stream = blob.stream().pipeThrough(ds);
    const response = new Response(stream);
    const buffer = await response.arrayBuffer();
    return new Uint8Array(buffer);
}
""",
)
private external fun jsBrowserDecompress(data: JsAny, format: JsString): JsAny // Promise

internal actual suspend fun browserDecompress(
    input: JsByteArray,
    algorithm: CompressionAlgorithm,
): JsByteArray {
    val format = algorithm.toBrowserFormat().toJsString()
    val result = jsBrowserDecompress(input.ref, format).unsafeCast<Promise<JsAny?>>().await() as JsAny
    return JsByteArray(result)
}

// ============================================================================
// Node.js Transform stream
// ============================================================================

internal actual class NodeTransformHandle(
    val ref: JsAny,
)

@JsFun(
    """
(algorithm, level, windowBits, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = { level: level };
    if (windowBits !== 0) options.windowBits = windowBits;
    if (dictionary != null) options.dictionary = dictionary;
    switch (algorithm) {
        case 0: return zlib.createDeflate(options);
        case 1: return zlib.createGzip(options);
        case 2: return zlib.createDeflateRaw(options);
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
}
""",
)
private external fun jsCreateCompressStream(
    algorithm: Int,
    level: Int,
    windowBits: Int,
    dictionary: JsAny?,
): JsAny

internal actual fun createCompressStream(
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    windowBits: WindowBits,
    dictionary: JsByteArray?,
): NodeTransformHandle {
    val handle = jsCreateCompressStream(algorithm.toOrdinal(), level.value, windowBits.sizeLog2, dictionary?.ref)
    return NodeTransformHandle(jsWithErrorListener(handle))
}

@JsFun(
    """
(algorithm, windowBits, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = {};
    if (algorithm === 2) options.finishFlush = zlib.constants.Z_SYNC_FLUSH;
    if (windowBits !== 0) options.windowBits = windowBits;
    if (dictionary != null) options.dictionary = dictionary;
    switch (algorithm) {
        case 0: return zlib.createInflate(options);
        case 1: return zlib.createGunzip(options);
        case 2: return zlib.createInflateRaw(options);
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
}
""",
)
private external fun jsCreateDecompressStream(
    algorithm: Int,
    windowBits: Int,
    dictionary: JsAny?,
): JsAny

internal actual fun createDecompressStream(
    algorithm: CompressionAlgorithm,
    windowBits: WindowBits,
    dictionary: JsByteArray?,
): NodeTransformHandle {
    val handle = jsCreateDecompressStream(algorithm.toOrdinal(), windowBits.sizeLog2, dictionary?.ref)
    return NodeTransformHandle(jsWithErrorListener(handle))
}

// A zlib error destroys the stream and emits `error` on the next tick; with no listener Node treats
// that as uncaught and the process exits. The sync path reads the error from the stream itself and
// the async paths add their own listeners, so this one only keeps the deferred emit from being uncaught.
@JsFun("(stream) => { stream.on('error', () => {}); return stream; }")
private external fun jsWithErrorListener(stream: JsAny): JsAny

@JsFun(
    """
(stream, inputs) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    return new Promise((resolve, reject) => {
        const chunks = [];
        stream.on('readable', () => {
            let chunk;
            while (null !== (chunk = stream.read())) {
                chunks.push(new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.length));
            }
        });
        stream.once('error', (err) => reject(new Error(String(err))));
        for (let i = 0; i < inputs.length; i++) {
            stream.write(inputs[i]);
        }
        stream.flush(zlib.constants.Z_SYNC_FLUSH, () => {
            let chunk;
            while (null !== (chunk = stream.read())) {
                chunks.push(new Uint8Array(chunk.buffer, chunk.byteOffset, chunk.length));
            }
            stream.removeAllListeners('readable');
            resolve(chunks);
        });
    });
}
""",
)
private external fun jsWriteAndFlush(stream: JsAny, inputs: JsAny): JsAny // Promise

@JsFun("(arr) => arr.length")
private external fun jsJsArrayLength(arr: JsAny): Int

@JsFun("(arr, i) => arr[i]")
private external fun jsJsArrayGet(
    arr: JsAny,
    i: Int,
): JsAny

internal actual suspend fun NodeTransformHandle.writeAndFlush(inputs: List<JsByteArray>): List<JsByteArray> {
    val jsInputs = jsNewArray()
    for (input in inputs) jsArrayPush(jsInputs, input.ref)
    val resultArr = jsWriteAndFlush(ref, jsInputs).unsafeCast<Promise<JsAny?>>().await() as JsAny
    val len = jsJsArrayLength(resultArr)
    return (0 until len).map { JsByteArray(jsJsArrayGet(resultArr, it)) }
}

@JsFun(
    """
(stream, inputs) => {
    return new Promise((resolve, reject) => {
        const chunks = [];
        stream.on('data', (chunk) => chunks.push(chunk));
        stream.on('error', (err) => reject(new Error(String(err))));
        stream.on('end', () => {
            const buf = Buffer.concat(chunks);
            resolve(new Uint8Array(buf.buffer, buf.byteOffset, buf.length));
        });
        for (let i = 0; i < inputs.length; i++) {
            stream.write(inputs[i]);
        }
        stream.end();
    });
}
""",
)
private external fun jsWriteAndEnd(stream: JsAny, inputs: JsAny): JsAny // Promise

internal actual suspend fun NodeTransformHandle.writeAndEnd(inputs: List<JsByteArray>): JsByteArray {
    val jsInputs = jsNewArray()
    for (input in inputs) jsArrayPush(jsInputs, input.ref)
    val result = jsWriteAndEnd(ref, jsInputs).unsafeCast<Promise<JsAny?>>().await() as JsAny
    return JsByteArray(result)
}

@JsFun("(stream) => stream.destroy()")
private external fun jsDestroyStream(stream: JsAny)

internal actual fun NodeTransformHandle.destroy() = jsDestroyStream(ref)

@JsFun("(stream) => stream.reset()")
private external fun jsResetStream(stream: JsAny)

internal actual fun NodeTransformHandle.resetState() = jsResetStream(ref)

// ============================================================================
// Persistent sync zlib (writeSync loop on the stream's C++ handle)
// ============================================================================

@JsFun(
    """
(stream, chunk, flushFlag) => {
    // Mirrors Node's internal processChunkSync but preserves the handle (no _close()).
    // Exits when output buffer has room left (availOutAfter > 0), ensuring the
    // Z_SYNC_FLUSH trailer is fully drained even when output fills exactly at input
    // exhaustion. See JS-side processSyncPersistent for full notes.
    const handle = stream._handle;
    if (handle == null) throw new Error('zlib handle is null — stream was closed or finished');
    const chunkSize = stream._chunkSize;
    const state = stream._writeState;
    const buffers = [];
    let nread = 0;
    let availInBefore = chunk.length;
    let inOff = 0;
    let buffer = stream._outBuffer;
    let offset = stream._outOffset;
    let availOutBefore = chunkSize - offset;
    for (;;) {
        handle.writeSync(flushFlag, chunk, inOff, availInBefore, buffer, offset, availOutBefore);
        // A zlib error (corrupt input) calls the handle's onerror synchronously, which destroys the
        // stream and closes the handle; _writeState is then stale, and another writeSync would hit
        // Node's native "already finalized" assertion and abort the process.
        if (stream._handle !== handle) {
            const e = stream.errored;
            throw e ? new Error('zlib failed: ' + e.message + ' (' + e.code + ')') : new Error('zlib stream closed during a write');
        }
        const availOutAfter = state[0];
        const availInAfter = state[1];
        const inDelta = availInBefore - availInAfter;
        const have = availOutBefore - availOutAfter;
        if (have > 0) {
            buffers.push(buffer.slice(offset, offset + have));
            offset += have;
            nread += have;
        }
        if (availOutAfter === 0 || offset >= chunkSize) {
            availOutBefore = chunkSize;
            offset = 0;
            buffer = Buffer.allocUnsafe(chunkSize);
        }
        if (availOutAfter === 0) {
            inOff += inDelta;
            availInBefore = availInAfter;
            continue;
        }
        break;
    }
    stream._outBuffer = buffer;
    stream._outOffset = offset;
    if (nread === 0) return new Uint8Array(0);
    const result = Buffer.concat(buffers, nread);
    return new Uint8Array(result.buffer, result.byteOffset, result.length);
}
""",
)
private external fun jsProcessSyncPersistent(
    stream: JsAny,
    chunk: JsAny,
    flushFlag: Int,
): JsAny

internal actual fun NodeTransformHandle.processSync(
    input: JsByteArray,
    flushFlag: Int,
): JsByteArray = JsByteArray(jsProcessSyncPersistent(ref, input.ref, flushFlag))

@JsFun(
    """
(stream, chunk, flushFlag) => {
    // `_processChunk` without a callback is synchronous; it runs the writeSync loop
    // internally and `_close()`s the C++ handle when finished.
    return stream._processChunk(chunk, flushFlag);
}
""",
)
private external fun jsProcessSyncOneShot(
    stream: JsAny,
    chunk: JsAny,
    flushFlag: Int,
): JsAny

internal actual fun NodeTransformHandle.processSyncOneShot(
    input: JsByteArray,
    flushFlag: Int,
): JsByteArray = JsByteArray(jsProcessSyncOneShot(ref, input.ref, flushFlag))

@JsFun(
    """
() => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    return (p.getBuiltinModule ? p.getBuiltinModule(m) : require(m)).constants.Z_SYNC_FLUSH;
}
""",
)
private external fun jsZSyncFlush(): Int

@JsFun(
    """
() => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    return (p.getBuiltinModule ? p.getBuiltinModule(m) : require(m)).constants.Z_FINISH;
}
""",
)
private external fun jsZFinish(): Int

internal actual fun zlibSyncFlushFlag(): Int = jsZSyncFlush()

internal actual fun zlibFinishFlag(): Int = jsZFinish()

// ============================================================================
// One-shot Transform stream
// ============================================================================

@JsFun(
    """
(inputs, algorithm, level, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = { level: level };
    if (dictionary != null) options.dictionary = dictionary;
    let stream;
    switch (algorithm) {
        case 0: stream = zlib.createDeflate(options); break;
        case 1: stream = zlib.createGzip(options); break;
        case 2: stream = zlib.createDeflateRaw(options); break;
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
    return new Promise((resolve, reject) => {
        const chunks = [];
        stream.on('data', (chunk) => chunks.push(chunk));
        stream.on('error', (err) => reject(new Error(String(err))));
        stream.on('end', () => {
            const buf = Buffer.concat(chunks);
            resolve(new Uint8Array(buf.buffer, buf.byteOffset, buf.length));
        });
        for (let i = 0; i < inputs.length; i++) stream.write(inputs[i]);
        stream.end();
    });
}
""",
)
private external fun jsTransformCompressOneShot(
    inputs: JsAny,
    algorithm: Int,
    level: Int,
    dictionary: JsAny?,
): JsAny // Promise

internal actual suspend fun nodeTransformCompressOneShot(
    inputs: List<JsByteArray>,
    algorithm: CompressionAlgorithm,
    level: CompressionLevel,
    dictionary: JsByteArray?,
): JsByteArray {
    val jsInputs = jsNewArray()
    for (input in inputs) jsArrayPush(jsInputs, input.ref)
    val promise = jsTransformCompressOneShot(jsInputs, algorithm.toOrdinal(), level.value, dictionary?.ref)
    val result = promise.unsafeCast<Promise<JsAny?>>().await() as JsAny
    return JsByteArray(result)
}

@JsFun(
    """
(inputs, algorithm, dictionary) => {
    const m = 'zl' + 'ib';
    const p = globalThis.process;
    const zlib = p.getBuiltinModule ? p.getBuiltinModule(m) : require(m);
    const options = {};
    if (algorithm === 2) options.finishFlush = zlib.constants.Z_SYNC_FLUSH;
    if (dictionary != null) options.dictionary = dictionary;
    let stream;
    switch (algorithm) {
        case 0: stream = zlib.createInflate(options); break;
        case 1: stream = zlib.createGunzip(options); break;
        case 2: stream = zlib.createInflateRaw(options); break;
        default: throw new Error('Unknown algorithm: ' + algorithm);
    }
    return new Promise((resolve, reject) => {
        const chunks = [];
        stream.on('data', (chunk) => chunks.push(chunk));
        stream.on('error', (err) => reject(new Error(String(err))));
        stream.on('end', () => {
            const buf = Buffer.concat(chunks);
            resolve(new Uint8Array(buf.buffer, buf.byteOffset, buf.length));
        });
        for (let i = 0; i < inputs.length; i++) stream.write(inputs[i]);
        stream.end();
    });
}
""",
)
private external fun jsTransformDecompressOneShot(inputs: JsAny, algorithm: Int, dictionary: JsAny?): JsAny // Promise

internal actual suspend fun nodeTransformDecompressOneShot(
    inputs: List<JsByteArray>,
    algorithm: CompressionAlgorithm,
    dictionary: JsByteArray?,
): JsByteArray {
    val jsInputs = jsNewArray()
    for (input in inputs) jsArrayPush(jsInputs, input.ref)
    val promise = jsTransformDecompressOneShot(jsInputs, algorithm.toOrdinal(), dictionary?.ref)
    val result = promise.unsafeCast<Promise<JsAny?>>().await() as JsAny
    return JsByteArray(result)
}

// ============================================================================
// Utility
// ============================================================================

/** Map CompressionAlgorithm to ordinal for passing to JS (0=Deflate, 1=Gzip, 2=Raw). */
private fun CompressionAlgorithm.toOrdinal(): Int =
    when (this) {
        CompressionAlgorithm.Deflate -> 0
        CompressionAlgorithm.Gzip -> 1
        CompressionAlgorithm.Raw -> 2
    }
