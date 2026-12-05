package com.ditchoom.buffer

import java.io.RandomAccessFile
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.CharBuffer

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
     * Final classes only: the check is a type test and a field read, never a virtual call.
     */
    protected sealed class Lifetime {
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
            private var freed = false

            val isAlive: Boolean get() = !freed

            fun free() {
                freed = true
            }

            fun checkAlive() {
                if (freed) throw IllegalStateException("Buffer used after its native memory was freed")
            }
        }

        /** A slice made through a public constructor that only knows how to ask its parent. */
        class ParentState(
            private val isParentFreed: () -> Boolean,
        ) : Lifetime() {
            fun checkAlive() {
                if (isParentFreed()) throw IllegalStateException("Slice used after parent buffer freed")
            }
        }
    }

    /** Throws [IllegalStateException] if this buffer's memory has been freed. */
    protected fun checkAlive() {
        if (lifetime !== Lifetime.Unmanaged) checkFreeable()
    }

    // Kept out of checkAlive so the unmanaged path every default buffer takes is one reference compare.
    private fun checkFreeable() {
        when (val l = lifetime) {
            is Lifetime.FreeFlag -> l.checkAlive()
            is Lifetime.ParentState -> l.checkAlive()
            Lifetime.Unmanaged -> Unit
        }
    }

    private val view: ByteBuffer = byteBuffer

    /**
     * The ByteBuffer every data operation goes through. The one getter in the hierarchy (left
     * `open` only for binary compatibility; nothing in this library overrides it), so a call site
     * that sees many buffer types still binds it statically: a field load and a reference compare,
     * plus a type test and a plain field read for a deterministic buffer.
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

    override fun readString(
        length: Int,
        charset: Charset,
    ): String {
        val finalPosition = buffer.position() + length
        val readBuffer = byteBuffer.asReadOnlyBuffer()
        (readBuffer as Buffer).limit(finalPosition)
        val decoded = charset.toDecoder().decodeReusing(readBuffer, length)
        buffer.position(finalPosition)
        return decoded
    }

    override fun writeByte(byte: Byte): WriteBuffer {
        try {
            byteBuffer.put(byte)
        } catch (e: java.nio.BufferOverflowException) {
            throw BufferOverflowException(
                "Buffer overflow: cannot write 1 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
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
            throw BufferOverflowException(
                "Buffer overflow: cannot write 2 byte(s) at position ${position()} " +
                    "(limit=${limit()}, remaining=${remaining()})",
                e,
            )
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

    override fun writeString(
        text: CharSequence,
        charset: Charset,
    ): WriteBuffer {
        // Native-backed buffers encode UTF-8 straight to the address (no per-byte session() check,
        // no intermediate char[]/byte[]). Heap buffers and non-UTF-8 fall through to the encoder,
        // whose encodeArrayLoop is already fast for heap destinations.
        if (charset == Charset.UTF8 && tryWriteUtf8ToNative(text)) {
            return this
        }
        val encoder = charset.toEncoder()
        encoder.reset()
        val result = encoder.encode(CharBuffer.wrap(text), byteBuffer, true)
        if (result.isOverflow) {
            throw BufferOverflowException(
                "Buffer overflow: cannot encode $charset string of ${text.length} char(s) at position " +
                    "${position()} (limit=${limit()}, remaining=${remaining()})",
            )
        }
        if (result.isError) {
            // Malformed input or unmappable character: surface the JDK's typed CharacterCodingException
            // rather than silently emitting a partial/substituted encoding.
            result.throwException()
        }
        return this
    }

    /**
     * UTF-8 fast path for native-backed buffers: encode [text] straight to the native address and
     * advance the position, returning true. The default returns false so heap buffers (and any
     * native buffer without a resolvable address) fall back to the [java.nio.charset.CharsetEncoder]
     * path. Overridden by [DirectJvmBuffer] and the FFM buffers, which have a native base address.
     */
    protected open fun tryWriteUtf8ToNative(text: CharSequence): Boolean = false

    /**
     * Substituting twin of [tryWriteUtf8ToNative] for the [Utf8.Lenient] policy: same native
     * fast path, but unpaired surrogates become U+FFFD instead of throwing.
     */
    protected open fun tryWriteUtf8LenientToNative(text: CharSequence): Boolean = false

    override fun <W> writeText(
        text: CharSequence,
        policy: TextPolicy<W, *>,
    ): W = dispatchWriteText(text, policy) { t -> writeUtf8Substituting(t) }

    override fun <D> readText(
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
        // Decode straight off the (possibly native) ByteBuffer with the JDK decoder in REPORT
        // mode — one pass, no staging: for well-formed input any correct UTF-8 decoder produces
        // identical UTF-16, so the cross-platform byte contract is safe. Only ill-formed input
        // (the rare path) stages a copy for the reference decoder's canonical answer.
        val window = byteBuffer.asReadOnlyBuffer()
        (window as Buffer).limit(start + length)
        return try {
            val decoded = Charset.UTF8.toDecoder().decodeReusing(window, length)
            buffer.position(start + length)
            policy.decoded(decoded)
        } catch (
            @Suppress("SwallowedException") e: java.nio.charset.CharacterCodingException,
        ) {
            // Deliberately swallowed: the JDK error is only a detection signal — the canonical
            // answer comes from the reference contract below.
            //
            // The one staging copy in the read pipeline, and it serves BOTH results. U+FFFD
            // placement and the reported byte offset are this library's implementation-
            // independent contract, so the reference decoder is the single authority for each —
            // never the platform decoder, whose replacement behavior AND whose stopping point on
            // ill-formed input both vary (JDK versions, Android libcore). Reading the offset off
            // `window.position()` would make this the one platform whose `byteOffset` is produced
            // by different code than the contract it must match, leaving agreement to hold only
            // for the vectors someone remembered to test.
            val bytes = ByteArray(length)
            val staging = byteBuffer.asReadOnlyBuffer()
            (staging as Buffer).limit(start + length)
            staging.get(bytes)
            when (policy) {
                Utf8.Lenient -> {
                    val value = Utf8TextDecoder.decodeSubstituting(bytes, 0, length)
                    buffer.position(start + length)
                    policy.decoded(value)
                }
                // Atomic rejection: the decode ran against `window`, a duplicate, so this
                // buffer's position never left `start`.
                Utf8.Strict, Utf8.Checked ->
                    policy.malformedRead(Utf8TextDecoder.firstMalformedOffset(bytes, 0, length))
                is CustomTextPolicy -> error("unreachable: handled above")
            }
        }
    }

    /** Encodes with U+FFFD substitution and returns the bytes written. */
    private fun writeUtf8Substituting(text: CharSequence): Int {
        val start = position()
        if (!tryWriteUtf8LenientToNative(text)) {
            // Heap fallback: the REPLACE-configured encoder writes into the backing array directly.
            val encoder = utf8LenientEncoder.get()
            encoder.reset()
            val result = encoder.encode(CharBuffer.wrap(text), byteBuffer, true)
            if (result.isOverflow) {
                throw BufferOverflowException(
                    "Buffer overflow: cannot encode UTF-8 string of ${text.length} char(s) at position " +
                        "${position()} (limit=${limit()}, remaining=${remaining()})",
                )
            }
            // REPLACE mode cannot produce malformed/unmappable results for UTF-8, so `result` needs no
            // malformed/unmappable branch — but the encode is not finished until `flush`, and skipping
            // it silently dropped a TRAILING unpaired surrogate's replacement on Android.
            //
            // `CharsetEncoder` requires flush after the final `encode` (endOfInput = true), and the two
            // JDKs disagree about how much that call is still owed. A trailing high surrogate leaves the
            // encoder holding the pending half: the JDK emits its replacement during `encode`, so the
            // omission was invisible for years, while Android's ICU-backed encoder emits it only here.
            // Measured on ART (API 33), encoding a lone surrogate with a U+FFFD replacement:
            //
            //     encode -> UNDERFLOW, wrote 0, input fully consumed
            //     flush  -> UNDERFLOW, wrote 3
            //
            // So `Utf8.Lenient` — documented "identical bytes on every platform" — wrote nothing at all
            // on Android for any text ENDING in an unpaired surrogate, while `utf8Size()` still counted
            // the three bytes it promises to match. Text with a surrogate anywhere but last was already
            // correct, because the following char forces the encoder to resolve it during `encode`;
            // that is why this hid behind every corpus whose ill-formed cases were not final.
            val flushed = encoder.flush(byteBuffer)
            if (flushed.isOverflow) {
                throw BufferOverflowException(
                    "Buffer overflow: cannot flush UTF-8 encoding of ${text.length} char(s) at position " +
                        "${position()} (limit=${limit()}, remaining=${remaining()})",
                )
            }
        }
        return position() - start
    }

    override fun write(buffer: ReadBuffer) {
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
            copyByteBufferRange(unwrapped.byteBuffer, sourceOffset, byteBuffer, pos, length)
            position(pos + length)
        } else {
            copyRangeByIndex(source, sourceOffset, length)
        }
    }

    /**
     * Optimized XOR mask using ByteBuffer getLong/putLong with forced BIG_ENDIAN.
     */
    override fun xorMask(
        mask: Int,
        maskOffset: Int,
    ) {
        if (mask == 0) return
        val pos = position()
        val lim = limit()
        val size = lim - pos
        if (size == 0) return

        // Rotate the mask so that mask byte at (maskOffset % 4) becomes byte 0
        val shift = (maskOffset and 3) * Byte.SIZE_BITS
        val rotatedMask =
            if (shift == 0) mask else (mask shl shift) or (mask ushr (Int.SIZE_BITS - shift))

        // Create 8-byte mask (big-endian: rotatedMask repeated twice)
        val maskLong = (rotatedMask.toLong() shl Int.SIZE_BITS) or (rotatedMask.toLong() and LOW_INT_MASK)

        // Use a duplicate with BIG_ENDIAN to avoid byte-order interference
        val dup = byteBuffer.duplicate()
        (dup as java.nio.Buffer).position(pos)
        (dup as java.nio.Buffer).limit(lim)
        dup.order(java.nio.ByteOrder.BIG_ENDIAN)

        var offset = pos
        // Process 8 bytes at a time
        while (offset + Long.SIZE_BYTES <= lim) {
            val value = dup.getLong(offset)
            dup.putLong(offset, value xor maskLong)
            offset += Long.SIZE_BYTES
        }

        // Handle remaining bytes using the ORIGINAL mask with offset
        val maskByte0 = (mask ushr MASK_BYTE0_SHIFT).toByte()
        val maskByte1 = (mask ushr MASK_BYTE1_SHIFT).toByte()
        val maskByte2 = (mask ushr MASK_BYTE2_SHIFT).toByte()
        val maskByte3 = mask.toByte()
        var i = offset - pos
        while (offset < lim) {
            val maskByte =
                when ((i + maskOffset) and 3) {
                    0 -> maskByte0
                    1 -> maskByte1
                    2 -> maskByte2
                    else -> maskByte3
                }
            byteBuffer.put(offset, (byteBuffer.get(offset).toInt() xor maskByte.toInt()).toByte())
            offset++
            i++
        }
    }

    /**
     * Optimized fused copy + XOR mask using ByteBuffer getLong/putLong.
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

        // Rotate the mask so that mask byte at (maskOffset % 4) becomes byte 0
        val shift = (maskOffset and 3) * Byte.SIZE_BITS
        val rotatedMask =
            if (shift == 0) mask else (mask shl shift) or (mask ushr (Int.SIZE_BITS - shift))
        val maskLong = (rotatedMask.toLong() shl Int.SIZE_BITS) or (rotatedMask.toLong() and LOW_INT_MASK)

        val actualSource = source.unwrapFully()
        val srcBB =
            if (actualSource is BaseJvmBuffer) {
                val dup = actualSource.byteBuffer.duplicate()
                dup.order(java.nio.ByteOrder.BIG_ENDIAN)
                dup
            } else {
                null
            }

        val dstDup = byteBuffer.duplicate()
        (dstDup as java.nio.Buffer).position(position())
        dstDup.order(java.nio.ByteOrder.BIG_ENDIAN)

        var srcOff = source.position()
        var dstOff = position()
        var processed = 0

        if (srcBB != null) {
            // Fast path: both are JVM ByteBuffers, use getLong/putLong
            while (processed + Long.SIZE_BYTES <= size) {
                val value = srcBB.getLong(srcOff)
                dstDup.putLong(dstOff, value xor maskLong)
                srcOff += Long.SIZE_BYTES
                dstOff += Long.SIZE_BYTES
                processed += Long.SIZE_BYTES
            }
        }

        // Handle remaining bytes (or all bytes if source wasn't a JVM buffer)
        val maskByte0 = (mask ushr MASK_BYTE0_SHIFT).toByte()
        val maskByte1 = (mask ushr MASK_BYTE1_SHIFT).toByte()
        val maskByte2 = (mask ushr MASK_BYTE2_SHIFT).toByte()
        val maskByte3 = mask.toByte()

        while (processed < size) {
            val srcByte =
                if (srcBB != null) {
                    srcBB.get(srcOff)
                } else {
                    source.get(srcOff)
                }
            val maskByte =
                when ((processed + maskOffset) and 3) {
                    0 -> maskByte0
                    1 -> maskByte1
                    2 -> maskByte2
                    else -> maskByte3
                }
            byteBuffer.put(dstOff, (srcByte.toInt() xor maskByte.toInt()).toByte())
            srcOff++
            dstOff++
            processed++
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
     * Optimized content comparison using ByteBuffer.mismatch() on Java 11+ via multi-release JAR.
     * Falls back to default ReadBuffer.contentEquals() on Java 8 and Android.
     */
    override fun contentEquals(other: ReadBuffer): Boolean {
        if (remaining() != other.remaining()) return false
        return mismatch(other) == -1
    }

    /**
     * Optimized mismatch using ByteBuffer.mismatch() on Java 11+ via multi-release JAR.
     * Falls back to default ReadBuffer.mismatch() on Java 8 and Android.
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
     * Optimized single byte indexOf using native array operations.
     */
    override fun indexOf(byte: Byte): Int {
        val pos = position()
        val remaining = remaining()

        if (byteBuffer.hasArray()) {
            val array = byteBuffer.array()
            val offset = byteBuffer.arrayOffset() + pos
            for (i in 0 until remaining) {
                if (array[offset + i] == byte) {
                    return i
                }
            }
            return -1
        }

        // Direct buffer - use get()
        for (i in 0 until remaining) {
            if (byteBuffer.get(pos + i) == byte) {
                return i
            }
        }
        return -1
    }

    /**
     * Optimized Short indexOf using ByteBuffer operations.
     */
    override fun indexOf(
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
    override fun indexOf(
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
    override fun indexOf(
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
            // Direct buffer - write byte by byte
            for (i in 0 until count) {
                byteBuffer.put(value)
            }
        }
        return this
    }

    private companion object {
        /** Low 32 bits of a Long, used to splice an Int mask into the high+low halves of a Long. */
        const val LOW_INT_MASK = 0xFFFFFFFFL

        /** Bit shift to extract mask byte 0 (most-significant byte) of a 4-byte mask. */
        const val MASK_BYTE0_SHIFT = 24

        /** Bit shift to extract mask byte 1 of a 4-byte mask. */
        const val MASK_BYTE1_SHIFT = 16

        /** Bit shift to extract mask byte 2 of a 4-byte mask. */
        const val MASK_BYTE2_SHIFT = 8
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
