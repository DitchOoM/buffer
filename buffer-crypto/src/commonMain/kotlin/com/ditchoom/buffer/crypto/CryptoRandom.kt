package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.WriteBuffer
import kotlin.random.Random

/**
 * Fills the remaining bytes of [dest] (position to limit) with cryptographically secure
 * random bytes, advancing its position to the limit.
 *
 * Backed by each platform's CSPRNG: `java.security.SecureRandom` (JVM/Android),
 * `SecRandomCopyBytes` (Apple), and `crypto.getRandomValues` (js/wasmJs — this WebCrypto
 * call is synchronous, unlike `SubtleCrypto`).
 */
expect fun cryptoRandomInto(dest: WriteBuffer)

/**
 * Returns a freshly allocated, read-ready buffer of [size] cryptographically secure
 * random bytes, allocated via [factory].
 */
fun cryptoRandom(
    size: ByteCount,
    factory: BufferFactory = BufferFactory.Default,
): PlatformBuffer {
    val out = factory.allocate(size)
    cryptoRandomInto(out)
    out.resetForRead()
    return out
}

/**
 * A [Random] whose every draw is pulled fresh from the platform CSPRNG — the same source as
 * [cryptoRandomInto] — rather than from a seeded PRNG. Reach for it wherever an API takes a
 * `kotlin.random.Random` but the result must be unpredictable: minting IDs, invite codes, tokens, or
 * nonces. You inherit `Random`'s unbiased helpers ([Random.nextInt] with a bound, [Random.nextLong],
 * `List.random`, `MutableList.shuffle`) over secure bytes, instead of hand-rolling range reduction
 * on top of [cryptoRandom] and reintroducing modulo bias.
 *
 * Not seedable and not reproducible by design — [Random.nextBits] draws new entropy on every call, so
 * the instance carries no seed state and is safe to share across threads. It is a `Random` for its
 * algebra, not for repeatability; for deterministic test data, use a seeded [Random] instead.
 *
 * Each draw is one platform CSPRNG call, so this is sized for occasional secret minting, not a hot
 * loop. Being a thread-safe shared value, it cannot buffer draws behind a lock-free path; for
 * high-throughput secure random, fill a buffer once with [cryptoRandomInto] and consume it.
 */
val secureRandom: Random = SecureRandomSource

private object SecureRandomSource : Random() {
    override fun nextBits(bitCount: Int): Int =
        // Kotlin's takeUpperBits idiom: keep the top `bitCount` bits of a full 32-bit draw, and mask
        // the whole result to 0 when bitCount == 0. `-bitCount shr (SIZE_BITS - 1)` broadcasts the sign
        // bit — 0 for bitCount == 0 (all bits cleared), -1 for bitCount in 1..32 (identity). A bare
        // `ushr (SIZE_BITS - bitCount)` would return the full int for bitCount == 0, since Kotlin masks
        // shift counts mod 32.
        (cryptoRandomInt() ushr (Int.SIZE_BITS - bitCount)) and (-bitCount shr (Int.SIZE_BITS - 1))
}

/**
 * One cryptographically secure random [Int] from the platform CSPRNG, without a [PlatformBuffer]
 * round-trip. JVM/Android draw from a shared [java.security.SecureRandom] (no allocation); Apple/Linux
 * fill an `Int` through a small `memScoped` arena; js/wasm read from a reused module-level `Int32Array`
 * scratch. Backs [secureRandom]'s `nextBits`; for more than a few bytes prefer [cryptoRandomInto].
 */
internal expect fun cryptoRandomInt(): Int
