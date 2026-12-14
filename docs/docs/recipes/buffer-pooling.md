---
sidebar_position: 1
title: Buffer Pooling
---

# Buffer Pooling

Buffer pooling minimizes allocation overhead in performance-critical code like network I/O and protocol parsing.

## Why Pool Buffers?

Without pooling, every network request allocates a new buffer and waits for GC to clean it up. With pooling, buffers are reused — the same memory handles thousands of requests:

```
Without pooling: 10,000 requests = 10,000 allocations + GC pressure
With pooling:    10,000 requests = ~64 allocations (maxPoolSize), no GC pressure
```

```
Without pooling:                    With pooling:
Request 1: allocate → use → GC     Request 1: acquire → use → release (back to pool)
Request 2: allocate → use → GC     Request 2: acquire (reuse!) → use → release
Request 3: allocate → use → GC     Request 3: acquire (reuse!) → use → release
...                                 ...
```

Benefits:
- Fewer allocations
- Less GC pressure
- More predictable latency
- Better cache locality

## Creating a Pool

```kotlin
import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ThreadingMode

val pool = BufferPool(
    threadingMode = ThreadingMode.SingleThreaded,  // or MultiThreaded
    maxPoolSize = 64,
    defaultBufferSize = 8 * 1024,  // 8KB
    factory = BufferFactory.Default,
)

// Byte order is chosen per allocation, not on the pool itself:
val buffer = pool.allocate(1024.bytes, ByteOrder.BIG_ENDIAN)
```

## Threading Modes

### SingleThreaded

Fastest option when pool access is confined to one thread:

```kotlin
val pool = BufferPool(threadingMode = ThreadingMode.SingleThreaded)
```

Use when:
- Single-threaded event loop
- Coroutine with single dispatcher
- Thread-confined access

### MultiThreaded

Lock-free implementation for concurrent access:

```kotlin
val pool = BufferPool(threadingMode = ThreadingMode.MultiThreaded)
```

Use when:
- Multiple threads acquire/release
- Acquire on I/O thread, release from processing thread
- Shared pool across coroutine dispatchers

## Recommended Patterns

### withBuffer (Preferred)

Automatic acquire and release:

```kotlin
pool.withBuffer(1024) { buffer ->
    buffer.writeInt(42)
    buffer.writeString("Hello")
    buffer.resetForRead()

    // Process buffer...
    sendToNetwork(buffer)
}  // Automatically released
```

### withPool (Scoped Lifetime)

Pool created and cleaned up automatically:

```kotlin
import com.ditchoom.buffer.pool.withPool

withPool(defaultBufferSize = 8192) { pool ->
    // Use pool for multiple operations
    repeat(1000) {
        pool.withBuffer { buffer ->
            processRequest(buffer)
        }
    }
}  // Pool cleared, all buffers released
```

### Manual Acquire/Release

When buffer lifetime spans multiple scopes:

```kotlin
val buffer = pool.acquire(1024)
try {
    buffer.writeInt(42)
    // ... use buffer ...
} finally {
    buffer.freeNativeMemory()  // Always release! (or pool.release(buffer))
}
```

## Pool Lifecycle

![Buffer Pool Lifecycle](/img/pool-lifecycle.svg)

## Pool Statistics

Monitor pool efficiency:

```kotlin
val stats = pool.stats()
println("Pool hits: ${stats.poolHits}")      // Reused from pool
println("Pool misses: ${stats.poolMisses}")  // Needed new allocation
println("Peak size: ${stats.peakPoolSize}")  // Max buffers in pool
```

## Size Matching

Pools return buffers of at least the requested size:

```kotlin
// Request 100 bytes
val buffer = pool.acquire(100)
// May receive a 1024-byte buffer from pool

// Always use the actual capacity if needed
println(buffer.capacity)  // Might be > 100
```

## Cleaning Up

```kotlin
// Free every idle buffer (replaces the old clear())
pool.trim()

// Or keep some warm: free idle memory until at most 1 MiB stays idle
pool.trim(keep = 1.MiB)

// After a trim the pool is still usable. Memory in use is never freed.
```

## BufferPool.io: OS-I/O memory

`BufferPool.io` is the process's pool for memory that goes to the operating system (socket reads and writes, file
I/O): native, page-aligned runs of 64 KiB carved from 1 MiB slabs, multi-threaded and lock-free. A warm
`acquireRaw`/`releaseRaw` allocates nothing. It never answers less than 2 KiB, caps its idle memory at 16 MiB (slabs
whose runs are all idle are freed above that), and trims itself on memory pressure:

- **Android**: an `androidx.startup` initializer registers `ComponentCallbacks2` (hidden or low memory: keep 1 MiB;
  background: keep nothing). Opt out with `tools:node="remove"` on the `com.ditchoom.buffer.pool.IoPoolTrimInitializer`
  `<meta-data>` in the `androidx.startup.InitializationProvider` provider, then call `BufferPool.io.trim()` from your own callback.
- **Apple**: a `DISPATCH_SOURCE_TYPE_MEMORYPRESSURE` source (warning: keep 1 MiB; critical: keep nothing).
- **JVM, Linux, Node**: only the idle cap. A server may call `BufferPool.io.trim()` after a spike.

OS plug-ins (an io_uring registered-buffer table) learn where slabs live through the opt-in `@SlabHookApi`
`SlabHook`; a slab is freed only after the hook says the OS has let go of it.

## Complete Example: Network Server

```kotlin
class NetworkServer {
    private val pool = BufferPool(
        threadingMode = ThreadingMode.MultiThreaded,
        maxPoolSize = 128,
        defaultBufferSize = 4096
    )

    suspend fun handleConnection(socket: Socket) {
        pool.withBuffer(4096) { readBuffer ->
            // Read from socket
            val bytesRead = socket.read(readBuffer)
            readBuffer.resetForRead()

            // Parse request
            val request = parseRequest(readBuffer)

            // Generate response
            pool.withBuffer(4096) { writeBuffer ->
                serializeResponse(response, writeBuffer)
                writeBuffer.resetForRead()
                socket.write(writeBuffer)
            }
        }
    }

    fun shutdown() {
        pool.trim()
    }
}
```

## Best Practices

1. **Use withBuffer** - automatic cleanup prevents leaks
2. **Match threading mode** to your access pattern
3. **Size appropriately** - too large wastes memory, too small defeats pooling
4. **Clear on shutdown** - release resources when done
5. **Monitor stats** - tune maxPoolSize based on actual usage
