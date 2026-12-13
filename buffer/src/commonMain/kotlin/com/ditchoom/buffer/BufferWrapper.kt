package com.ditchoom.buffer

/**
 * For a [PlatformBuffer] that wraps another one: [wrapped] is the buffer that holds the bytes. It is how code that needs the
 * platform's own memory (a socket handing a buffer to the kernel, a codec reading through a native pointer, a hash or
 * cipher) finds it through your wrapper. A wrapper that does not implement it looks opaque: such code reads the buffer
 * through its public methods, which can cost a copy, or refuses it.
 *
 * What [wrapped] must return:
 * - the buffer whose memory this wrapper reads and writes, and no other. Never a copy: a copy would let the caller
 *   write to bytes this wrapper never sees;
 * - a buffer with the same position, limit and byte order as this wrapper, so a read or write through it lands on the
 *   bytes this wrapper would have read or written. A wrapper that keeps its own position or limit apart from the
 *   inner one's (a view over part of it) is not a [BufferWrapper];
 * - a buffer that stays valid for as long as the wrapper is used. A wrapper that can be released (a pooled buffer)
 *   throws from [wrapped] once it has been, rather than return memory that is no longer its own.
 *
 * Calling [wrapped] must be cheap and free of side effects: it returns a field, and allocates nothing.
 *
 * [unwrapFully] follows [wrapped] from wrapper to wrapper until it reaches a buffer that is not a [BufferWrapper], so a
 * wrapper around another wrapper needs to return only the buffer it holds. A wrapper that returns itself ends the
 * walk there. A chain that never ends (a wrapper reachable from its own [wrapped]) fails with an
 * [IllegalStateException] after [MAX_UNWRAP_DEPTH] steps rather than loop for ever.
 *
 * Example, a wrapper that counts the bytes written through it and still lets native code reach the memory:
 * ```
 * class CountingBuffer(private val inner: PlatformBuffer) : PlatformBuffer by inner, BufferWrapper {
 *     var written = 0L
 *         private set
 *
 *     override fun wrapped(): PlatformBuffer = inner
 *
 *     override fun writeByte(byte: Byte): WriteBuffer {
 *         written++
 *         inner.writeByte(byte)
 *         return this
 *     }
 * }
 * ```
 * `by inner` forwards every other call, so there is nothing else to write, and no base class to extend:
 * [wrapped] is the only member to add.
 */
interface BufferWrapper {
    fun wrapped(): PlatformBuffer
}

/** The most wrappers [unwrapFully] follows before it decides the chain is a cycle. */
internal const val MAX_UNWRAP_DEPTH = 256
