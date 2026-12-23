package com.ditchoom.buffer

import java.io.RandomAccessFile
import java.nio.Buffer
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater

// IndexOutOfBoundsException is exactly the type the JDK throws from absolute-index
// ByteBuffer.get/put(index, ...) and System.arraycopy; it is the most specific catchable
// type here and is translated (with cause preserved) into the library's buffer exceptions.
@Suppress("TooGenericExceptionCaught")
abstract class BaseJvmBuffer protected constructor(
    byteBuffer: ByteBuffer,
    val fileRef: RandomAccessFile?,
    protected val lifetime: Lifetime,
) : PlatformBuffer {
    constructor(
        byteBuffer: ByteBuffer,
        fileRef: RandomAccessFile? = null,
    ) : this(byteBuffer, fileRef, Lifetime.Unmanaged)

    /** A view into [sliceOf]'s memory: freed when, and checked like, [sliceOf]. */
    protected constructor(
        byteBuffer: ByteBuffer,
        sliceOf: BaseJvmBuffer,
    ) : this(byteBuffer, null, sliceOf.lifetime)

    /**
     * Who frees the memory behind [byteBuffer]. Every data operation checks it, so a buffer whose
     * memory was freed under it throws [IllegalStateException] instead of touching freed memory.
     * Final classes only: the check is a reference compare and a field read, never a virtual call.
     */
    protected sealed class Lifetime {
        /** False while the memory is there for certain. One field for every freeable kind, so that [checkAlive] needs no type test. */
        @JvmField
        internal var asks = false

        /** GC-managed, or not ours to free: nothing to check. */
        object Unmanaged : Lifetime()

        /**
         * Memory a deterministic buffer frees itself; [free] is called with the memory going.
         *
         * A plain field, not volatile: a free that happens-before a use (same thread, or handed over
         * through any synchronization) is seen by it, and a free racing a use on another thread is
         * outside the contract either way (it could land between the check and the access). A
         * volatile read on every data operation measured about 7x slower reads on a slice.
         */
        class FreeFlag : Lifetime() {
            val isAlive: Boolean get() = !asks

            fun free() {
                asks = true
            }

            fun checkAlive() {
                if (asks) throw IllegalStateException("Buffer used after its native memory was freed")
            }
        }

        /** A slice made through a public constructor that only knows how to ask its parent. */
        class ParentState(
            private val isParentFreed: () -> Boolean,
        ) : Lifetime() {
            init {
                asks = true
            }

            fun checkAlive() {
                if (isParentFreed()) throw IllegalStateException("Slice used after parent buffer freed")
            }
        }
    }

    /**
     * Throws [IllegalStateException] if this buffer's memory has been freed.
     *
     * Every scan is shared by all kinds of buffers, so the JIT compiles this for whatever a program mixes. Hence:
     * - No call on a path that is taken: C2 left the one that was here out of line as soon as a program read deterministic
     *   buffers now and then, and with a call in a loop nothing is hoisted out of it, for the unmanaged buffers too.
     *   [refuse] only runs when a buffer was freed, or for [Lifetime.ParentState].
     * - Nothing is read from [Lifetime.Unmanaged]: it is one object for the whole process, and its cache line is shared with
     *   whatever the collector puts beside it. Reading a flag there made heap scans on eight threads 2.5 times as slow in every
     *   third JVM.
     */
    protected fun checkAlive() {
        val l = lifetime
        if (l !== Lifetime.Unmanaged && l.asks) refuse(l)
    }

    private fun refuse(l: Lifetime) {
        when (l) {
            is Lifetime.FreeFlag -> l.checkAlive()
            is Lifetime.ParentState -> l.checkAlive()
            Lifetime.Unmanaged -> Unit
        }
    }

    private val view: ByteBuffer = byteBuffer

    /** The reusable range duplicate's claim state (see [RangeSlot]); [Unclaimed][RangeSlot.Unclaimed] until a range copy needs one. */
    @Volatile
    internal var rangeSlot: RangeSlot = RangeSlot.Unclaimed

    /**
     * Runs [block] with a duplicate of this buffer's ByteBuffer to re-point (position, limit) and bulk-copy through, without
     * touching this buffer's own position or limit. One duplicate is made lazily and reused: claimed with one atomic exchange,
     * released by one release store, so the steady state allocates nothing. While another thread holds it, [block] gets a fresh duplicate
     * for that call only, counted in [RangeDuplicateFallbacks]. Only the runtimes without the bulk absolute get/put call this.
     */
    internal inline fun <R> withRangeDuplicate(block: (ByteBuffer) -> R): R {
        val claim = claimRangeDuplicate()
        try {
            return block(claim.buffer)
        } finally {
            releaseRangeDuplicate(claim)
        }
    }

    /** Frees a [RangeSlot.Reusable] claim with a release store (no full fence: the next claimant's exchange orders it); a fresh one is dropped. */
    internal fun releaseRangeDuplicate(claim: RangeDuplicate) {
        if (claim is RangeSlot.Reusable) RANGE_SLOT.lazySet(this, claim)
    }

    internal fun claimRangeDuplicate(): RangeDuplicate =
        when (val slot = RANGE_SLOT.getAndSet(this, RangeSlot.Held)) {
            is RangeSlot.Reusable -> slot
            RangeSlot.Unclaimed -> RangeSlot.Reusable(byteBuffer.duplicate())
            RangeSlot.Held -> {
                RangeDuplicateFallbacks.count.incrementAndGet()
                RangeDuplicate.Fresh(byteBuffer.duplicate())
            }
        }

    /**
     * The ByteBuffer every data operation goes through. The one getter in the hierarchy (left
     * `open` only for binary compatibility; nothing in this library overrides it), so a call site
     * that sees many buffer types still binds it statically: a field load and a reference compare,
     * plus a type test and a plain field read for a deterministic buffer.
     *
     * Once taken out, the ByteBuffer and every view of it keep the memory of a garbage-collected buffer alive by themselves.
     * They do not stop an explicit free: after a buffer of [BufferFactory.deterministic] is freed, this getter throws, but a
     * ByteBuffer taken out before that reads and writes freed memory without an error. Drop it before you free the buffer.
     */
    open val byteBuffer: ByteBuffer
        get() {
            checkAlive()
            return view
        }

    override val byteOrder =
        when (byteBuffer.order()) {
            java.nio.ByteOrder.BIG_ENDIAN -> ByteOrder.BIG_ENDIAN
            java.nio.ByteOrder.LITTLE_ENDIAN -> ByteOrder.LITTLE_ENDIAN
            else -> ByteOrder.BIG_ENDIAN
        }

    // Use Buffer reference to avoid NoSuchMethodException between JVM. see https://stackoverflow.com/q/61267495
    private val buffer = byteBuffer as Buffer

    override fun resetForRead() {
        buffer.flip()
    }

    override fun resetForWrite() {
        buffer.clear()
    }

    override fun setLimit(limit: Int) {
        checkLimitBounds(limit, capacity)
        buffer.limit(limit)
    }

    override val capacity = buffer.capacity()

    override fun readByte(): Byte =
        try {
            byteBuffer.get()
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 1 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun get(index: Int): Byte =
        try {
            byteBuffer.get(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 1 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun readByteArray(size: Int): ByteArray =
        try {
            byteBuffer.toArray(size)
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $size byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        } catch (e: IndexOutOfBoundsException) {
            // Heap-backed path uses System.arraycopy which throws ArrayIndexOutOfBoundsException
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $size byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun readInto(
        dst: ByteArray,
        offset: Int,
        length: Int,
    ) {
        if (length == 0) return
        try {
            if (byteBuffer.hasArray()) {
                // Heap-backed: skip the JNI hop with direct System.arraycopy.
                val src = byteBuffer.array()
                val srcPos = byteBuffer.arrayOffset() + position()
                System.arraycopy(src, srcPos, dst, offset, length)
                (byteBuffer as Buffer).position(position() + length)
            } else {
                // ByteBuffer.get(byte[], int, int) copies into dst and advances position.
                byteBuffer.get(dst, offset, length)
            }
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $length byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }
    }

    abstract override fun slice(byteOrder: ByteOrder): PlatformBuffer

    // The ByteBuffer's own bulk copy: no address lookup, and none of the array-less direct buffer's
    // ByteBuffer.compact() failure on ART.
    override fun moveWithin(
        from: Int,
        to: Int,
        length: Int,
    ) {
        checkMoveRange(from, to, length)
        moveWithinByteBuffer(byteBuffer, from, to, length)
    }

    abstract override fun slice(
        offset: Int,
        length: Int,
        byteOrder: ByteOrder,
    ): PlatformBuffer

    override fun readShort(): Short =
        try {
            byteBuffer.short
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 2 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun getShort(index: Int): Short =
        try {
            byteBuffer.getShort(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 2 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun readInt(): Int =
        try {
            byteBuffer.int
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 4 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun getInt(index: Int): Int =
        try {
            byteBuffer.getInt(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 4 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun readLong(): Long =
        try {
            byteBuffer.long
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 8 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun getLong(index: Int): Long =
        try {
            byteBuffer.getLong(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 8 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun readFloat(): Float =
        try {
            byteBuffer.float
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 4 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun getFloat(index: Int): Float =
        try {
            byteBuffer.getFloat(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 4 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun readDouble(): Double =
        try {
            byteBuffer.double
        } catch (e: java.nio.BufferUnderflowException) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read 8 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }

    override fun getDouble(index: Int): Double =
        try {
            byteBuffer.getDouble(index)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferUnderflowException(
                "Index out of bounds: cannot read 8 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }

    override fun writeFloat(float: Float): WriteBuffer {
        try {
            byteBuffer.putFloat(float)
        } catch (e: java.nio.BufferOverflowException) {
            throw BufferOverflowException(
                "Buffer overflow: cannot write 4 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }
        return this
    }

    override fun set(
        index: Int,
        float: Float,
    ): WriteBuffer {
        try {
            byteBuffer.putFloat(index, float)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 4 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    override fun writeDouble(double: Double): WriteBuffer {
        try {
            byteBuffer.putDouble(double)
        } catch (e: java.nio.BufferOverflowException) {
            throw BufferOverflowException(
                "Buffer overflow: cannot write 8 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }
        return this
    }

    override fun set(
        index: Int,
        double: Double,
    ): WriteBuffer {
        try {
            byteBuffer.putDouble(index, double)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 8 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    // Out of line so each fixed-width write stays under C2's always-inline size: the message is
    // built only when a write overflows.
    private fun writeOverflow(
        bytes: Int,
        cause: java.nio.BufferOverflowException,
    ): BufferOverflowException =
        BufferOverflowException(
            "Buffer overflow: cannot write $bytes byte(s) at position ${position()} " +
                "(limit=${limit()}, remaining=${remaining()})",
            cause,
        )

    override fun writeByte(byte: Byte): WriteBuffer {
        try {
            byteBuffer.put(byte)
        } catch (e: java.nio.BufferOverflowException) {
            throw writeOverflow(1, e)
        }
        return this
    }

    override fun set(
        index: Int,
        byte: Byte,
    ): WriteBuffer {
        try {
            byteBuffer.put(index, byte)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 1 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    override fun writeBytes(
        bytes: ByteArray,
        offset: Int,
        length: Int,
    ): WriteBuffer {
        try {
            byteBuffer.put(bytes, offset, length)
        } catch (e: java.nio.BufferOverflowException) {
            throw BufferOverflowException(
                "Buffer overflow: cannot write $length byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }
        return this
    }

    override fun writeShort(short: Short): WriteBuffer {
        try {
            byteBuffer.putShort(short)
        } catch (e: java.nio.BufferOverflowException) {
            throw writeOverflow(2, e)
        }
        return this
    }

    override fun set(
        index: Int,
        short: Short,
    ): WriteBuffer {
        try {
            byteBuffer.putShort(index, short)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 2 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    override fun writeInt(int: Int): WriteBuffer {
        try {
            byteBuffer.putInt(int)
        } catch (e: java.nio.BufferOverflowException) {
            throw writeOverflow(4, e)
        }
        return this
    }

    override fun set(
        index: Int,
        int: Int,
    ): WriteBuffer {
        try {
            byteBuffer.putInt(index, int)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 4 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    override fun writeLong(long: Long): WriteBuffer {
        try {
            byteBuffer.putLong(long)
        } catch (e: java.nio.BufferOverflowException) {
            throw writeOverflow(8, e)
        }
        return this
    }

    override fun set(
        index: Int,
        long: Long,
    ): WriteBuffer {
        try {
            byteBuffer.putLong(index, long)
        } catch (e: IndexOutOfBoundsException) {
            throw BufferOverflowException(
                "Index out of bounds: cannot write 8 byte(s) at index $index (limit=${limit()})",
                e,
            )
        }
        return this
    }

    /**
     * UTF-8 fast path for native-backed buffers: encode [text] straight to the native address (unpaired surrogates become
     * U+FFFD), advance the position and return true. The default returns false so heap buffers (and any native buffer
     * without a resolvable address) take the array / absolute-put path. Overridden by [DirectJvmBuffer] and the FFM buffers.
     */
    protected open fun tryWriteUtf8LenientToNative(text: CharSequence): Boolean = false

    /**
     * [tryWriteUtf8LenientToNative] for the strict write: the one pass throws [java.nio.charset.MalformedInputException] where it
     * meets an unpaired surrogate, with the position unchanged.
     */
    protected open fun tryWriteUtf8StrictToNative(text: CharSequence): Boolean = false

    /**
     * Strict UTF-8 decode of `[start, start + length)` straight off a native address, or null when this buffer has no
     * such address (or it is freed / the range is out of bounds), in which case the caller takes the staged path.
     * Throws [java.nio.charset.CharacterCodingException] on ill-formed input like the staged decode.
     * Overridden by the FFM buffers, where the byte accessor is a JIT intrinsic (the Unsafe accessor is slower than staging).
     */
    protected open fun decodeUtf8Native(
        start: Int,
        length: Int,
    ): String? = null

    /**
     * Strict UTF-8 of `[start, start + length)` by absolute index, or null when it is ill-formed: neither this buffer's position
     * nor limit is read or moved, so views over one base can decode at once. The scratch decoder [readUtf8TextJvm] uses for a
     * buffer that has no direct decode; a native-address decode is not used here, it measured slower than the staged one.
     */
    internal fun decodeUtf8Range(
        start: Int,
        length: Int,
    ): String? =
        try {
            val scratch = utf8DecodeScratch.get()
            if (byteBuffer.hasArray()) {
                scratch.decodeArrayRange(byteBuffer.array(), byteBuffer.arrayOffset() + start, length)
            } else {
                scratch.decode(this, start, length, absolute = true)
            }
        } catch (
            @Suppress("SwallowedException") e: java.nio.charset.CharacterCodingException,
        ) {
            null
        }

    internal fun <D> readUtf8TextJvm(
        length: Int,
        policy: TextPolicy<*, D>,
    ): D {
        if (policy is CustomTextPolicy) return dispatchReadText(this, length, policy)
        val start = position()
        if (length < 0 || remaining() < length) {
            throw BufferUnderflowException(
                "Buffer underflow: cannot read $length byte(s) at position $start " +
                    "(limit=${limit()}, remaining=${remaining()})",
            )
        }
        // One strict pass on the happy path (Utf8DecodeScratch: straight off a heap array, or after
        // one bulk copy out of native memory). The read-only window this replaced hid the backing
        // array, so the JDK decoder took its byte-at-a-time buffer loop even on heap, and the
        // window itself was a per-call allocation.
        val source = byteBuffer
        val scratch = utf8DecodeScratch.get()
        return try {
            val decoded = decodeUtf8Native(start, length) ?: scratch.decode(this, start, length)
            buffer.position(start + length)
            policy.decoded(decoded)
        } catch (
            @Suppress("SwallowedException") e: java.nio.charset.CharacterCodingException,
        ) {
            // Deliberately swallowed: the decode error is only a detection signal. U+FFFD placement
            // and the reported byte offset are this library's implementation-independent contract,
            // so the reference decoder is the single authority for both — never a platform
            // decoder, whose replacement behavior and stopping point on ill-formed input vary
            // (JDK versions, Android libcore).
            val bytes: ByteArray
            val offset: Int
            if (source.hasArray()) {
                bytes = source.array()
                offset = source.arrayOffset() + start
            } else {
                bytes = scratch.stage(this, start, length)
                offset = 0
            }
            when (policy) {
                Utf8.Lenient -> {
                    val value = Utf8TextDecoder.decodeSubstituting(bytes, offset, length)
                    buffer.position(start + length)
                    policy.decoded(value)
                }
                // Atomic rejection: the decode never moved this buffer's position off `start`.
                Utf8.Strict, Utf8.Checked ->
                    policy.malformedRead(Utf8TextDecoder.firstMalformedOffset(bytes, offset, length))
                is CustomTextPolicy -> error("unreachable: handled above")
            }
        }
    }

    /** Encodes with U+FFFD substitution and returns the bytes written. */
    internal fun writeUtf8SubstitutingJvm(text: CharSequence): Int {
        val start = position()
        val destination = byteBuffer
        if (destination.hasArray()) {
            // Straight into the backing array: no CharBuffer wrapper per write.
            val array = destination.array()
            position(encodeUtf8SubstitutingToArray(text, array, destination.arrayOffset(), start, limit()))
        } else if (!tryWriteUtf8LenientToNative(text)) {
            // No array and no native address (Android, JDK 17-20 without --add-opens): absolute puts.
            position(encodeUtf8SubstitutingToByteBuffer(text, destination, start, limit()))
        }
        return position() - start
    }

    /**
     * Encodes in one pass that rejects an unpaired surrogate where it is met. Returns the bytes written, or `~index` of the first
     * unpaired surrogate with the position unchanged (the bytes the pass stored before it are past the position). A text that does
     * not fit reports the unpaired surrogate first, if it has one, as the checked-first order did.
     */
    internal fun writeUtf8StrictJvm(text: CharSequence): Int {
        val start = position()
        val destination = byteBuffer
        try {
            if (destination.hasArray()) {
                val array = destination.array()
                position(encodeUtf8RejectingToArray(text, array, destination.arrayOffset(), start, limit()))
            } else if (!tryWriteUtf8StrictToNative(text)) {
                position(encodeUtf8RejectingToByteBuffer(text, destination, start, limit()))
            }
        } catch (
            @Suppress("SwallowedException") e: java.nio.charset.MalformedInputException,
        ) {
            return Utf8TextEncoder.firstMalformedIndex(text).inv()
        } catch (
            @Suppress("SwallowedException") overflow: BufferOverflowException,
        ) {
            val bad = Utf8TextEncoder.firstMalformedIndex(text)
            if (bad >= 0) return bad.inv()
            throw overflow
        }
        return position() - start
    }

    override fun write(buffer: ReadBuffer) {
        if (buffer is ReadView) return buffer.drainTo(this)
        val actual = buffer.unwrapFully()
        try {
            if (actual is BaseJvmBuffer) {
                byteBuffer.put(actual.byteBuffer)
            } else {
                byteBuffer.put(buffer.readByteArray(buffer.remaining()))
            }
        } catch (e: java.nio.BufferOverflowException) {
            throw BufferOverflowException(
                "Buffer overflow: cannot write ${buffer.remaining()} byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
        }
    }

    // A heap source is one array put; any other JVM source is an absolute ByteBuffer-to-ByteBuffer
    // copy, so no address (and no --add-opens) is needed and nothing is allocated.
    override fun write(
        source: ReadBuffer,
        sourceOffset: Int,
        length: Int,
    ) = writeRange(source, sourceOffset, length) { unwrapped ->
        if (unwrapped is BaseJvmBuffer) {
            val pos = position()
            copyByteBufferRange(unwrapped, sourceOffset, byteBuffer, pos, length)
            position(pos + length)
        } else {
            copyRangeByIndex(source, sourceOffset, length)
        }
    }

    // Address of byteBuffer's index 0 for unchecked 8-byte access (see UncheckedLongAccess.kt), resolved
    // on first use and kept in a plain field: a race only recomputes the same address. 0 = unavailable.
    private var uncheckedBase: Long = UNRESOLVED_BASE

    internal fun uncheckedBase(): Long {
        var base = uncheckedBase
        if (base == UNRESOLVED_BASE) {
            base = uncheckedBaseAddress(view)
            uncheckedBase = base
        }
        return base
    }

    /**
     * XOR mask 8 bytes at a time. A direct buffer goes through its address in native order; otherwise
     * absolute getLong/putLong in the buffer's own order. The mask is byte-swapped to match either
     * way, so nothing is allocated.
     */
    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        if (mask == 0) return
        val pos = position()
        val lim = limit()
        if (lim == pos) return
        val bb = byteBuffer
        val base = uncheckedBase()

        var offset = pos
        if (base != 0L) {
            val maskLong = maskLongIn(NATIVE_ORDER, mask, maskOffset)
            // One index from 0, not offsets from pos: the shape C2 unrolls and vectorizes.
            val start = base + pos
            val longBytes = (lim - pos) and LONG_ALIGN_MASK
            var i = 0L
            while (i < longBytes) {
                uncheckedPutLong(start + i, uncheckedGetLong(start + i) xor maskLong)
                i += Long.SIZE_BYTES
            }
            offset += longBytes
        } else {
            val maskLong = maskLongIn(bb.order(), mask, maskOffset)
            val longBytes = (lim - pos) and LONG_ALIGN_MASK
            var i = 0
            while (i < longBytes) {
                bb.putLong(pos + i, bb.getLong(pos + i) xor maskLong)
                i += Long.SIZE_BYTES
            }
            offset += longBytes
        }

        // Tail: byte by byte with the original mask, from the mask byte where the longs stopped.
        var i = offset - pos + maskOffset
        while (offset < lim) {
            bb.put(offset, (bb.get(offset).toInt() xor maskByte(mask, i)).toByte())
            offset++
            i++
        }
    }

    /**
     * Fused copy + XOR mask, 8 bytes at a time: through both addresses in native order when both are
     * direct, else absolute getLong/putLong in each ByteBuffer's own order (a source of the other
     * order is byte-swapped). Nothing is allocated.
     */
    override fun xorMaskCopy(
        source: ReadBuffer,
        mask: Int,
        maskOffset: Int,
    ) {
        val size = source.remaining()
        if (size == 0) return
        if (mask == 0) {
            write(source)
            return
        }
        if (size > remaining()) {
            throw BufferOverflowException(
                "Buffer overflow: cannot xorMaskCopy $size byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
            )
        }

        val dst = byteBuffer
        var srcOff = source.position()
        var dstOff = position()
        var processed = 0

        val actualSource = source.unwrapFully()
        if (actualSource is BaseJvmBuffer) {
            val src = actualSource.byteBuffer
            val srcBase = actualSource.uncheckedBase()
            val dstBase = uncheckedBase()
            if (srcBase != 0L && dstBase != 0L) {
                val maskLong = maskLongIn(NATIVE_ORDER, mask, maskOffset)
                // One index from 0, not three offsets: the shape C2 unrolls and vectorizes (3x on 4 KiB).
                val from = srcBase + srcOff
                val to = dstBase + dstOff
                val longBytes = size and LONG_ALIGN_MASK
                var i = 0L
                while (i < longBytes) {
                    uncheckedPutLong(to + i, uncheckedGetLong(from + i) xor maskLong)
                    i += Long.SIZE_BYTES
                }
                processed = longBytes
                srcOff += longBytes
                dstOff += longBytes
            } else {
                val maskLong = maskLongIn(dst.order(), mask, maskOffset)
                val longBytes = size and LONG_ALIGN_MASK
                val from = srcOff
                val to = dstOff
                var i = 0
                if (src.order() == dst.order()) {
                    while (i < longBytes) {
                        dst.putLong(to + i, src.getLong(from + i) xor maskLong)
                        i += Long.SIZE_BYTES
                    }
                } else {
                    while (i < longBytes) {
                        dst.putLong(to + i, java.lang.Long.reverseBytes(src.getLong(from + i)) xor maskLong)
                        i += Long.SIZE_BYTES
                    }
                }
                processed = longBytes
                srcOff += longBytes
                dstOff += longBytes
            }
            while (processed < size) {
                dst.put(dstOff, (src.get(srcOff).toInt() xor maskByte(mask, processed + maskOffset)).toByte())
                srcOff++
                dstOff++
                processed++
            }
        } else {
            val maskLong = maskLongIn(dst.order(), mask, maskOffset)
            val swap = source.byteOrder != byteOrder
            while (size - processed >= Long.SIZE_BYTES) {
                val word = source.getLong(srcOff)
                dst.putLong(dstOff, (if (swap) java.lang.Long.reverseBytes(word) else word) xor maskLong)
                srcOff += Long.SIZE_BYTES
                dstOff += Long.SIZE_BYTES
                processed += Long.SIZE_BYTES
            }
            // per-byte: the last seven bytes, too few for a word
            while (processed < size) {
                dst.put(dstOff, (source.get(srcOff).toInt() xor maskByte(mask, processed + maskOffset)).toByte())
                srcOff++
                dstOff++
                processed++
            }
        }

        source.position(srcOff)
        position(dstOff)
    }

    override fun position(newPosition: Int) {
        checkPositionBounds(newPosition, buffer.limit())
        buffer.position(newPosition)
    }

    override fun equals(other: Any?): Boolean = bufferEquals(this, other)

    override fun hashCode(): Int = bufferHashCode(this)

    override fun toString() = "Buffer[pos=${position()} lim=${limit()} cap=$capacity]"

    open fun close() {
        fileRef?.close()
    }

    override fun limit() = buffer.limit()

    override fun position() = buffer.position()

    /**
     * Optimized content comparison using ByteBuffer.mismatch() on the JVM.
     * Falls back to default ReadBuffer.contentEquals() on Android.
     */
    override fun contentEquals(other: ReadBuffer): Boolean {
        if (remaining() != other.remaining()) return false
        return mismatch(other) == -1
    }

    /**
     * Optimized mismatch using ByteBuffer.mismatch() on the JVM.
     * Falls back to default ReadBuffer.mismatch() on Android.
     */
    override fun mismatch(other: ReadBuffer): Int {
        val actualOther = other.unwrapFully()
        if (actualOther is BaseJvmBuffer) {
            val result = BufferMismatchHelper.mismatch(byteBuffer, actualOther.byteBuffer)
            if (result != USE_DEFAULT_MISMATCH) {
                return result
            }
        }
        return super.mismatch(other)
    }

    /**
     * Eight bytes at a time. A heap buffer is scanned in its array and any other through a local reference to its ByteBuffer: ART
     * reads the field again for each byte otherwise.
     */
    override fun indexOf(byte: Byte): Int {
        val bytes = byteBuffer
        val start = bytes.position()
        val length = bytes.remaining()
        if (bytes.hasArray()) {
            val array = bytes.array()
            val offset = bytes.arrayOffset() + start
            return bulkIndexOf(offset, length, byte, getLong = { bytes.getLong(it - offset + start) }, getByte = { array[it] })
        }
        return bulkIndexOf(start, length, byte, getLong = { bytes.getLong(it) }, getByte = { bytes.get(it) })
    }

    /** Hex decode, eight characters to four bytes at a time; the tail and a block with a bad character go byte by byte. */
    internal fun decodeHexIntoJvm(
        dest: WriteBuffer,
        offset: Int,
        length: Int,
    ) {
        var done = 0
        if (length and 1 == 0 && length / 2 <= dest.remaining()) {
            val swapIn = byteOrder != ByteOrder.BIG_ENDIAN
            val swapOut = dest.byteOrder != ByteOrder.BIG_ENDIAN
            while (length - done >= Long.SIZE_BYTES) {
                val raw = getLongUnchecked(offset + done)
                val chars = if (swapIn) java.lang.Long.reverseBytes(raw) else raw
                if (!allHexDigits(chars)) break
                val bytes = packHexDigits(chars)
                dest.writeInt(if (swapOut) Integer.reverseBytes(bytes) else bytes)
                done += Long.SIZE_BYTES
            }
        }
        decodeHexFallback(offset + done, length - done, { getUnchecked(it) }, { dest.writeByte(it) })
    }

    /**
     * Optimized Short indexOf using ByteBuffer operations.
     */
    internal fun indexOfShortJvm(
        value: Short,
        aligned: Boolean,
    ): Int {
        val pos = position()
        val remaining = remaining()
        if (remaining < 2) return -1

        val step = if (aligned) 2 else 1
        val searchLimit = remaining - 1
        for (i in 0 until searchLimit step step) {
            if (byteBuffer.getShort(pos + i) == value) {
                return i
            }
        }
        return -1
    }

    /**
     * Optimized Int indexOf using ByteBuffer operations.
     */
    internal fun indexOfIntJvm(
        value: Int,
        aligned: Boolean,
    ): Int {
        val pos = position()
        val remaining = remaining()
        if (remaining < Int.SIZE_BYTES) return -1

        val step = if (aligned) Int.SIZE_BYTES else 1
        val searchLimit = remaining - 3
        for (i in 0 until searchLimit step step) {
            if (byteBuffer.getInt(pos + i) == value) {
                return i
            }
        }
        return -1
    }

    /**
     * Optimized Long indexOf using ByteBuffer operations.
     */
    internal fun indexOfLongJvm(
        value: Long,
        aligned: Boolean,
    ): Int {
        val pos = position()
        val remaining = remaining()
        if (remaining < Long.SIZE_BYTES) return -1

        val step = if (aligned) Long.SIZE_BYTES else 1
        val searchLimit = remaining - 7
        for (i in 0 until searchLimit step step) {
            if (byteBuffer.getLong(pos + i) == value) {
                return i
            }
        }
        return -1
    }

    /**
     * Optimized fill using Arrays.fill for heap buffers.
     */
    override fun fill(value: Byte): WriteBuffer {
        val count = remaining()
        if (count == 0) return this

        if (byteBuffer.hasArray()) {
            val array = byteBuffer.array()
            val offset = byteBuffer.arrayOffset() + position()
            java.util.Arrays.fill(array, offset, offset + count, value)
            buffer.position(buffer.position() + count)
        } else {
            fillRange(position(), count, value)
            buffer.position(buffer.position() + count)
        }
        return this
    }

    private companion object {
        val RANGE_SLOT: AtomicReferenceFieldUpdater<BaseJvmBuffer, RangeSlot> =
            AtomicReferenceFieldUpdater.newUpdater(BaseJvmBuffer::class.java, RangeSlot::class.java, "rangeSlot")

        /** Low 32 bits of a Long, used to splice an Int mask into the high+low halves of a Long. */
        const val LOW_INT_MASK = 0xFFFFFFFFL

        /** Bit shift to extract mask byte 0 (most-significant byte) of a 4-byte mask. */
        const val MASK_BYTE0_SHIFT = 24

        /** Not yet looked up; [uncheckedBaseAddress] never returns it (0 means unavailable). */
        const val UNRESOLVED_BASE = -1L

        /** Rounds a byte count down to whole longs. */
        const val LONG_ALIGN_MASK = -Long.SIZE_BYTES

        val NATIVE_ORDER: java.nio.ByteOrder = java.nio.ByteOrder.nativeOrder()

        /**
         * The 4-byte big-endian [mask], started at mask byte [maskOffset] and repeated twice, as the
         * Long that a getLong/putLong in [order] XORs byte for byte.
         */
        fun maskLongIn(
            order: java.nio.ByteOrder,
            mask: Int,
            maskOffset: Int,
        ): Long {
            val shift = (maskOffset and 3) * Byte.SIZE_BITS
            val rotated = if (shift == 0) mask else (mask shl shift) or (mask ushr (Int.SIZE_BITS - shift))
            val bigEndian = (rotated.toLong() shl Int.SIZE_BITS) or (rotated.toLong() and LOW_INT_MASK)
            return if (order == java.nio.ByteOrder.BIG_ENDIAN) bigEndian else java.lang.Long.reverseBytes(bigEndian)
        }

        /** Byte [index] (mod 4) of the 4-byte big-endian [mask], as an Int for XOR. */
        fun maskByte(
            mask: Int,
            index: Int,
        ): Int = mask ushr (MASK_BYTE0_SHIFT - (index and 3) * Byte.SIZE_BITS)
    }
}

fun ByteBuffer.toArray(size: Int = remaining()): ByteArray =
    if (hasArray()) {
        val result = ByteArray(size)
        val buffer = this as Buffer
        System.arraycopy(this.array(), buffer.arrayOffset() + buffer.position(), result, 0, size)
        buffer.position(buffer.position() + size)
        result
    } else {
        val byteArray = ByteArray(size)
        get(byteArray)
        byteArray
    }
