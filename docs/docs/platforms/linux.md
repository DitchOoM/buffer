---
sidebar_position: 6
title: Linux
---

# Linux Platform

Buffer on Kotlin/Native Linux is GC-managed by default (`ByteArrayBuffer`), with an opt-in `NativeBuffer` (malloc/free) path for zero-copy I/O, particularly optimized for io_uring.

## Implementation

| Factory | Linux Type | Use Case |
|---------|------------|----------|
| `managed()` | `ByteArrayBuffer` | Managed memory, GC-friendly |
| `Default` | `ByteArrayBuffer` | Same as `managed()` |
| `shared()` | `ByteArrayBuffer` | Same as `managed()` (no Linux shared-memory backend) |
| `deterministic()` | `NativeBuffer` | Zero-copy I/O, io_uring, FFI — explicit cleanup via `.use {}` |

:::tip Need native memory?
For io_uring, epoll, or other FFI use cases that require a raw pointer, use `BufferFactory.deterministic().allocate(n)` rather than `Default` — `Default` is GC-managed and has no `nativeAddress`.
:::

## NativeBuffer: Native Memory

`NativeBuffer` uses `malloc`/`free` to allocate memory outside the Kotlin/Native GC heap:

- **Zero-copy I/O**: Memory can be passed directly to io_uring, epoll, or other system calls
- **No GC pressure**: Memory is not tracked by Kotlin/Native garbage collector
- **No pinning required**: Unlike `ByteArray`, no need to pin memory for native calls
- **Explicit cleanup**: Must be closed to free memory (or use `.use {}` extension)

### Memory Access

`NativeBuffer` implements `NativeMemoryAccess`, providing:

```kotlin
val buffer = NativeBuffer.allocate(65536.bytes)

// Direct native address for FFI/system calls
val ptr = buffer.nativeAddress.toCPointer<ByteVar>()!!
val size = buffer.nativeSize
```

## Usage with io_uring

`NativeBuffer` is designed for high-performance async I/O with io_uring:

```kotlin
val buffer = NativeBuffer.allocate(65536.bytes)
val ptr = buffer.nativeAddress.toCPointer<ByteVar>()!!

// Prepare io_uring read
io_uring_prep_recv(sqe, sockfd, ptr, buffer.capacity, 0)

// After completion, set position to bytes read
buffer.position(bytesRead)
buffer.resetForRead()

// Process data
val header = buffer.readInt()
// ...

// Caller must close when done
buffer.close()
```

## Deterministic Cleanup

For automatic memory management, use `BufferFactory.deterministic()` with the `.use {}` extension:

```kotlin
BufferFactory.deterministic().allocate(65536.bytes).use { buffer ->
    val ptr = buffer.nativeAddress.toCPointer<ByteVar>()!!

    // Use with io_uring...
    io_uring_prep_recv(sqe, sockfd, ptr, buffer.capacity.toULong(), 0)

    // Process after completion
    buffer.position(bytesRead)
    buffer.resetForRead()
    processData(buffer)
} // Memory freed automatically
```

## ByteArrayBuffer: Managed Memory

For workloads that don't need native memory access, `ByteArrayBuffer` provides GC-managed buffers:

```kotlin
// Explicitly request heap allocation
val buffer = BufferFactory.managed().allocate(1024.bytes)

// Or wrap existing ByteArray
val wrapped = BufferFactory.Default.wrap(existingByteArray)
```

### When to Use Each

| Use Case | Recommended |
|----------|-------------|
| io_uring / epoll | `NativeBuffer` (Direct) |
| FFI / C interop | `NativeBuffer` (Direct) |
| General compute | `ByteArrayBuffer` (Heap) |
| Wrapping existing data | `ByteArrayBuffer` (wrap) |

## Native Data Conversion

Convert buffers to Linux-native `NativeBuffer` wrapper for FFI:

```kotlin
val buffer = NativeBuffer.allocate(1024.bytes)
buffer.writeBytes(data)
buffer.resetForRead()

// Get NativeBuffer wrapper (copies for safety)
val nativeData = buffer.toNativeData()
val nativeBuffer: NativeBuffer = nativeData.nativeBuffer

// Access native pointer
val ptr = nativeBuffer.nativeAddress.toCPointer<ByteVar>()
val size = nativeBuffer.nativeSize
```

### Zero-Copy Behavior

| Conversion | ByteArrayBuffer (Heap) | NativeBuffer (Direct) |
|------------|------------------------|----------------------|
| `toNativeData()` | Copy | Copy (new allocation) |
| `toMutableNativeData()` | Copy | Copy (new allocation) |
| `toByteArray()` | Zero-copy (backing array) | Copy |

:::note Why Copy?
`NativeBuffer` uses `malloc`-allocated memory that must be explicitly freed. Returning a view would create ownership ambiguity. For zero-copy access, use the `NativeBuffer` directly:

```kotlin
val buffer = NativeBuffer.allocate(1024.bytes)
val ptr = buffer.nativeAddress.toCPointer<ByteVar>()
// Use ptr directly with io_uring or other system calls
```
:::

### Direct Native Access

For zero-copy I/O, access the native pointer directly instead of using conversion:

```kotlin
val buffer = NativeBuffer.allocate(65536.bytes)

// Direct pointer access - zero copy
val ptr = buffer.nativeAddress.toCPointer<ByteVar>()!!

// Use with io_uring
io_uring_prep_recv(sqe, sockfd, ptr, buffer.capacity.toULong(), 0)

// After completion
buffer.position(bytesRead)
buffer.resetForRead()
val data = buffer.readByteArray(bytesRead)
```

See [Platform Interop](../recipes/platform-interop) for more details.

## Best Practices

1. **Use Direct for I/O** - `NativeBuffer` avoids copies to/from kernel space
2. **Use `.use {}` extension** - Ensures memory is freed even on exceptions
3. **Pool buffers** - Reuse `NativeBuffer` instances to reduce malloc/free overhead
4. **Close explicitly** - If not using scopes, always close `NativeBuffer` when done
5. **Use Heap for short-lived data** - `ByteArrayBuffer` is simpler when native access isn't needed
