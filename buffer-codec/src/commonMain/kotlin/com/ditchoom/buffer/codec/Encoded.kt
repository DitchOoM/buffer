package com.ditchoom.buffer.codec

import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.MiB
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.WriteBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** How many bytes of one message are held before it must stream: 1 MiB. See [encodeOwned]. */
val DEFAULT_MESSAGE_BUDGET: ByteCount = 1.MiB

internal const val DEFAULT_MESSAGE_BUDGET_BYTES: Int = 1 shl 20

// The one place a released message's links go: back to the pool every encode draws from. A test names its own.
internal val ReturnToSharedLinks: (ChainedWriteBuffer) -> Unit = ::returnChain

/**
 * One encoded message, held as pooled links until it is released.
 *
 * - [Single] is one contiguous buffer; [Chain] is several links for a gather write. Both lend their bytes
 *   through [forEachLink] (nothing is allocated) or copy them with [copyTo]; both are valid until [close].
 * - **One owner at a time.** The encoder owns it from [encodeOwned] until it calls [handOff]; from then the
 *   consumer owns it and releases it. [close] returns every link to the pool exactly once, from either
 *   owner, however many times and from however many threads it is called: a cancelled or failed send
 *   closes it in a `finally` without knowing whether the sender got there first.
 * - Use after [close] is an [EncodedReleasedException]; a second [handOff] is an [EncodedOwnershipException].
 *
 * Reading is for the current owner, one thread at a time.
 */
@OptIn(ExperimentalAtomicApi::class)
sealed class Encoded protected constructor(
    private val chain: ChainedWriteBuffer,
    private val giveBack: (ChainedWriteBuffer) -> Unit,
) : AutoCloseable {
    private val owner = AtomicInt(HELD_BY_ENCODER)

    /** The encoded size. */
    val size: ByteCount = chain.position().bytes

    /** Who holds this now. */
    val ownership: Ownership
        get() =
            when (owner.load()) {
                HELD_BY_ENCODER -> Ownership.Encoder
                HELD_BY_CONSUMER -> Ownership.Consumer
                else -> Ownership.Released
            }

    /**
     * The encoder gives this to the consumer; the consumer releases it from here on. A second hand-off, or one after
     * [close], is an [EncodedOwnershipException].
     */
    fun handOff() {
        if (!owner.compareAndSet(HELD_BY_ENCODER, HELD_BY_CONSUMER)) {
            throw EncodedOwnershipException(ownership)
        }
    }

    /** Lends each contiguous run, in order, to [action] for a gather write; a view is valid only during the call. */
    inline fun forEachLink(action: (ReadBuffer) -> Unit) = held().forEachLink(action)

    /** Copies the encoded bytes into [destination] at its position, advancing it by [size]. */
    fun copyTo(destination: WriteBuffer) {
        held().copyTo(destination)
    }

    /** Returns every link to the pool, once, whoever calls it and however often. */
    override fun close() {
        while (true) {
            val current = owner.load()
            if (current == RELEASED) return
            if (owner.compareAndSet(current, RELEASED)) {
                giveBack(chain)
                return
            }
        }
    }

    @PublishedApi
    internal fun held(): ChainedWriteBuffer {
        if (owner.load() == RELEASED) throw EncodedReleasedException()
        return chain
    }

    /** A message that fits one contiguous buffer. */
    class Single internal constructor(
        chain: ChainedWriteBuffer,
        giveBack: (ChainedWriteBuffer) -> Unit = ReturnToSharedLinks,
    ) : Encoded(chain, giveBack)

    /** A message of several links, for a gather write. */
    class Chain internal constructor(
        chain: ChainedWriteBuffer,
        /** How many contiguous runs [forEachLink] lends. */
        val linkCount: Int,
        giveBack: (ChainedWriteBuffer) -> Unit = ReturnToSharedLinks,
    ) : Encoded(chain, giveBack)

    /** Who may use and release an [Encoded]. */
    enum class Ownership { Encoder, Consumer, Released }

    private companion object {
        const val HELD_BY_ENCODER = 0
        const val HELD_BY_CONSUMER = 1
        const val RELEASED = 2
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
 * The result is a [Encoded.Single] when it fits one contiguous run, else an [Encoded.Chain]. A failure from the
 * encoder returns the links before it escapes. This runs on the caller's thread: see [Codec] for where to call it.
 * A [budget] other than [DEFAULT_MESSAGE_BUDGET] makes one chain object per call rather than reusing a pooled one.
 */
@OptIn(ExperimentalAtomicApi::class)
fun <T> Codec<T>.encodeOwned(
    value: T,
    context: EncodeContext = EncodeContext.Empty,
    budget: ByteCount = DEFAULT_MESSAGE_BUDGET,
): Encoded {
    val min = wireSize(value).min
    if (min > budget) throw EncodeTooLargeException(min, budget)
    val chain = acquireChain(budget.toIntClamped())
    try {
        encode(chain, value, context)
        return when (val seal = chain.seal()) {
            is ChainSeal.Fits -> if (seal.linkCount == 1) Encoded.Single(chain) else Encoded.Chain(chain, seal.linkCount)
            is ChainSeal.TooLarge -> throw EncodeTooLargeException(seal.needed.bytes, budget)
        }
    } catch (
        @Suppress("TooGenericExceptionCaught") failure: Throwable,
    ) {
        returnChain(chain)
        throw failure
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
