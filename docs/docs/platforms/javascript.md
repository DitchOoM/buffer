---
sidebar_position: 4
title: JavaScript
---

# JavaScript Platform

Buffer on JS wraps `Uint8Array` with optional `SharedArrayBuffer` support.

## Implementation

| Factory | JS Type |
|---------|---------|
| `managed()` | `Uint8Array` (ArrayBuffer) |
| `Default` | `Uint8Array` (ArrayBuffer) |
| `shared()` | `Uint8Array` (SharedArrayBuffer) |

## SharedArrayBuffer

For multi-threaded scenarios (Web Workers):

```kotlin
val buffer = BufferFactory.shared().allocate(1024.bytes)

// Access the SharedArrayBuffer
val jsBuffer = buffer as JsBuffer
// jsBuffer.sharedArrayBuffer  // Only set when using shared() factory
```

### CORS Requirements

SharedArrayBuffer requires specific HTTP headers:

```
Cross-Origin-Opener-Policy: same-origin
Cross-Origin-Embedder-Policy: require-corp
```

### Webpack Configuration

Add to `webpack.config.d/headers.js`:

```javascript
if (config.devServer != null) {
    config.devServer.headers = {
        "Cross-Origin-Opener-Policy": "same-origin",
        "Cross-Origin-Embedder-Policy": "require-corp"
    }
}
```

Without these headers, falls back to regular `ArrayBuffer`.

## Node.js vs Browser

### Node.js

```kotlin
// Works with Node.js Buffer
val buffer = BufferFactory.Default.allocate(1024.bytes)
buffer.writeString("Hello from Kotlin/JS!")
```

### Browser

```kotlin
// Works with browser APIs
val buffer = BufferFactory.Default.allocate(1024.bytes)

// Can be used with Fetch API, WebSocket, etc.
buffer.writeBytes(responseData)
```

## Web Worker Communication

```kotlin
// Main thread
val sharedBuffer = BufferFactory.shared().allocate(1024.bytes)
sharedBuffer.writeInt(42)

// Pass to worker (zero-copy with SharedArrayBuffer)
worker.postMessage(sharedBuffer.toNativeData().arrayBuffer)

// Worker thread
val buffer = PlatformBuffer.wrap(receivedArrayBuffer)
val value = buffer.readInt()  // 42
```

## Native Data Conversion

Convert buffers to JavaScript-native types for Web API interop:

```kotlin
val buffer = BufferFactory.Default.allocate(1024.bytes)
buffer.writeBytes(data)
buffer.resetForRead()

// Get ArrayBuffer (for Fetch, WebSocket, etc.)
val nativeData = buffer.toNativeData()
val arrayBuffer: ArrayBuffer = nativeData.arrayBuffer
fetch(url, RequestInit(body = arrayBuffer))

// Get Int8Array (mutable view)
val mutableData = buffer.toMutableNativeData()
val int8Array: Int8Array = mutableData.int8Array
```

### Zero-Copy Behavior

| Conversion | JsBuffer |
|------------|----------|
| `toNativeData()` | Zero-copy only if the buffer spans the *entire* underlying `ArrayBuffer` at position 0; otherwise copies |
| `toMutableNativeData()` | Zero-copy (subarray view) |
| `toByteArray()` | Zero-copy (subarray) |

:::note ArrayBuffer Limitation
`ArrayBuffer` itself is immutable (you can't create a view of a portion). Zero-copy for `toNativeData()` therefore depends on the view covering the whole backing `ArrayBuffer` at offset 0 — a partial view (sliced, repositioned, or non-zero `byteOffset`) always requires a copy, whether or not the buffer is mutable. `Int8Array` (used by `toMutableNativeData()` and `toByteArray()`) supports zero-copy subarray views regardless of position.
:::

### Web API Examples

```kotlin
// Fetch API
val response = fetch(url).await()
val arrayBuffer = response.arrayBuffer().await()
val buffer = PlatformBuffer.wrap(arrayBuffer)

// WebSocket
webSocket.onmessage = { event ->
    val data = event.data as ArrayBuffer
    val buffer = PlatformBuffer.wrap(data)
    processMessage(buffer)
}

// Send via WebSocket
val buffer = BufferFactory.Default.allocate(1024.bytes)
buffer.writeInt(messageId)
buffer.writeString(payload)
buffer.resetForRead()
webSocket.send(buffer.toNativeData().arrayBuffer)
```

See [Platform Interop](../recipes/platform-interop) for more details.

## Best Practices

1. **Configure CORS headers** for SharedArrayBuffer
2. **Use SharedMemory** for Worker communication
3. **Pool buffers** for WebSocket message handling
4. **Handle fallback** when SharedArrayBuffer unavailable
