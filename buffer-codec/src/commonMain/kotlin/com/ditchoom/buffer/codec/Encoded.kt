package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.InternalBufferApi
import com.ditchoom.buffer.MiB
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.HELD_COMPACT_BELOW
import com.ditchoom.buffer.pool.SegmentsGone
import com.ditchoom.buffer.pool.byteSegmentsOf
import com.ditchoom.buffer.pool.runCountOf
import com.ditchoom.buffer.pool.writeInto
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.jvm.JvmInline

/** How many bytes of one message are held before it must stream: 1 MiB. See [encodeOwned]. */
val DEFAULT_MESSAGE_BUDGET: ByteCount = 1.MiB

internal const val DEFAULT_MESSAGE_BUDGET_BYTES: Int = 1 shl 20

/**
 * One encoded message, held as pooled links until it is released.
 *
 * A handle, not an object: a value over one `Long` (a pool slot and the generation it was issued under), so
 * encoding allocates nothing for it. Copying the handle copies the reference to the same message, and it is one
 * message with one owner whoever holds the copies.
 *
 * - It is one contiguous buffer or several links; [fold] tells which. Both lend their bytes through [forEachLink]
 *   (nothing is allocated) or copy them with [copyTo]; both are valid until [close].
 * - **One owner at a time.** The encoder owns it from [encodeOwned] until it calls [handOff]; from then the
 *   consumer owns it and releases it. [close] returns every link to the pool exactly once, from either
 *   owner, however many times and from however many threads it is called: a cancelled or failed send
 *   closes it in a `finally` without knowing whether the sender got there first.
 * - **A stale handle fails, it never reads another message.** Once released, the slot may carry a new message under
 *   a new generation; this handle's generation no longer matches, so every use of it is an
 *   [EncodedReleasedException] and its [close] does nothing to the new message.
 *
 * Reading is for the current owner, one thread at a time.
 */
@JvmInline
@OptIn(ExperimentalAtomicApi::class, InternalBufferApi::class)
value class Encoded internal constructor(
    private val handle: Long,
) {
    /** The encoded size. */
    val size: ByteCount get() = live().size.bytes

    /** Who holds this now; a released or stale handle is [Ownership.Released]. */
    val ownership: Ownership
        get() {
            val slot = LeaseTable.slot(handle)
            val state = slot.state.load()
            if (!LeaseTable.isCurrent(state, handle)) return Ownership.Released
            return if (LeaseTable.phaseOf(state) == LeaseTable.HELD_BY_ENCODER) Ownership.Encoder else Ownership.Consumer
        }

    /** Branches on the shape: [single] for one contiguous run, [chain] with its link count for several. */
    inline fun <R> fold(
        single: () -> R,
        chain: (linkCount: Int) -> R,
    ): R {
        val links = linkCount()
        return if (links == 1) single() else chain(links)
    }

    /** How many contiguous runs [forEachLink] lends: 1 for a single run. */
    fun linkCount(): Int = live().linkCount

    /**
     * The encoder gives this to the consumer; the consumer releases it from here on. A second hand-off, or one after
     * [close], is an [EncodedOwnershipException].
     */
    fun handOff() {
        val slot = LeaseTable.slot(handle)
        while (true) {
            val state = slot.state.load()
            if (!LeaseTable.isCurrent(state, handle) || LeaseTable.phaseOf(state) != LeaseTable.HELD_BY_ENCODER) {
                throw EncodedOwnershipException(ownership)
            }
            if (slot.state.compareAndSet(state, LeaseTable.withPhase(state, LeaseTable.HELD_BY_CONSUMER))) return
        }
    }

    /** Lends each contiguous run, in order, to [action] for a gather write; a view is valid only during the call. */
    inline fun forEachLink(action: (ReadBuffer) -> Unit) {
        val segments = held()
        try {
            segments.forEachRun(action)
        } catch (gone: SegmentsGone) {
            throw refusal(gone)
        }
    }

    /** A close from another thread landed while the runs were lent: the typed refusal, not the segments' own. */
    @PublishedApi
    internal fun refusal(gone: SegmentsGone): Throwable =
        if (LeaseTable.isCurrent(LeaseTable.slot(handle).state.load(), handle)) gone else EncodedReleasedException()

    /** Copies the encoded bytes into [destination] at its position, advancing it by [size]. */
    fun copyTo(destination: WriteBuffer) {
        val segments = held()
        try {
            segments.writeInto(destination)
        } catch (gone: SegmentsGone) {
            throw refusal(gone)
        }
    }

    /** Runs [block] and releases the message after it, whatever it does. */
    inline fun <R> use(block: (Encoded) -> R): R {
        try {
            return block(this)
        } finally {
            close()
        }
    }

    /** Returns every link to the pool, once, whoever calls it and however often; a stale handle does nothing. */
    fun close() {
        val slot = LeaseTable.slot(handle)
        while (true) {
            val state = slot.state.load()
            if (!LeaseTable.isCurrent(state, handle)) return
            // Read before the release: once the slot is free another encoder may refill it.
            val segments = slot.segments
            if (slot.state.compareAndSet(state, LeaseTable.withPhase(state, LeaseTable.RELEASED))) {
                LeaseTable.hintFree(slot.index)
                segments.close()
                return
            }
        }
    }

    @PublishedApi
    internal fun held(): ByteSegments = live().segments

    private fun live(): LeaseSlot {
        val slot = LeaseTable.slot(handle)
        if (!LeaseTable.isCurrent(slot.state.load(), handle)) throw EncodedReleasedException()
        return slot
    }

    /** Who may use and release an [Encoded]. */
    enum class Ownership { Encoder, Consumer, Released }

    internal companion object {
        /** Takes a slot for [segments], owned by the encoder; closing the message closes them. */
        fun issue(segments: ByteSegments): Encoded {
            val handle = LeaseTable.take()
            val slot = LeaseTable.slot(handle)
            slot.segments = segments
            slot.size = segments.size.toIntOrThrow()
            slot.linkCount = segments.runCountOf()
            return Encoded(handle)
        }
    }
}

/** An [Encoded] or [Prepared] was used after it was closed. */
class EncodedReleasedException : IllegalStateException("the encoded message was released")

/** [Encoded.handOff] when the message was no longer the encoder's: it was already handed off ([actual]) or released. */
class EncodedOwnershipException(
    val actual: Encoded.Ownership,
) : IllegalStateException("only the encoder can hand a message off, but it is $actual")

/** A message of [needed] bytes (at least) was asked of a budget of [limit]: stream it, or raise the budget. */
class EncodeTooLargeException(
    val needed: ByteCount,
    val limit: ByteCount,
) : IllegalStateException("the message needs $needed, past the $limit budget; stream its body or raise the budget")

/**
 * Encodes [value] once into pooled links and returns them as an [Encoded], owned by the caller (the encoder).
 *
 * The value is written straight into the links; when one fills, the bytes stay as written and encoding
 * continues in the next, a multi-byte value included, and a length prefix written ahead of its body is backfilled
 * into its link, which is held until the message ends. So a message is held in full, up to [budget]:
 *
 * - A value whose minimum size is already over [budget] is refused without encoding.
 * - Otherwise encoding stops keeping bytes at [budget]; the overflow is counted, and the result is an
 *   [EncodeTooLargeException] carrying the needed and the allowed size. Never an out-of-memory error.
 *
 * A value that must be bigger than the budget needs a streaming body (a QUIC stream end, HTTP/2 DATA frames,
 * chunked), not this.
 *
 * The result is one contiguous run or several links: [Encoded.fold] tells which. A failure from the
 * encoder returns the links before it escapes. This runs on the caller's thread: see [Codec] for where to call it.
 * A [budget] other than [DEFAULT_MESSAGE_BUDGET] makes one chain object per call rather than reusing a pooled one.
 */
@OptIn(InternalBufferApi::class)
fun <T> Codec<T>.encodeOwned(
    value: T,
    context: EncodeContext = EncodeContext.Empty,
    budget: ByteCount = DEFAULT_MESSAGE_BUDGET,
): Encoded {
    val size = wireSize(value, context)
    val min = size.min
    if (min > budget) throw EncodeTooLargeException(min, budget)
    val chain = acquireChain(budget.toIntClamped())
    try {
        // A value this small starts in a run of about its own size, so holding it pins that and not a 64 KiB run.
        val expected =
            size.fold(exact = { it }, atLeast = {
                _,
                likely,
                ->
                likely
            }, atMost = { _, likely -> likely }, between = { _, _, likely -> likely })
        if (expected <= HELD_COMPACT_BELOW) chain.expectBytes(expected.inWholeBytes.toInt())
        encode(chain, value, context)
        val handle = chain.sealHandle()
        if (handle < 0L) throw EncodeTooLargeException((-handle).bytes, budget)
        return Encoded.issue(byteSegmentsOf(handle))
    } finally {
        returnChain(chain) // empty once sealed; a failed encode gets its links back here
    }
}

/**
 * Whether encoding a value of this range should leave the caller's thread: an open-ended value, or one larger
 * than a pooled link, goes to a worker; a small exact or bounded one is encoded in place, since a thread hop
 * costs more than the encode.
 */
fun WireSize.shouldEncodeOffThread(): Boolean =
    fold(
        exact = { it.inWholeBytes > LINK_BYTES },
        atLeast = { _, _ -> true },
        atMost = { max, _ -> max.inWholeBytes > LINK_BYTES },
        between = { _, max, _ -> max.inWholeBytes > LINK_BYTES },
    )

private const val LINK_BYTES = com.ditchoom.buffer.pool.DEFAULT_NETWORK_BUFFER_SIZE
