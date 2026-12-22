package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.BufferWrapper
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.ByteOrder
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.crypto.CryptoTestVectors.ascii
import com.ditchoom.buffer.crypto.CryptoTestVectors.hexBuffer
import com.ditchoom.buffer.freeIfNeeded
import com.ditchoom.buffer.pool.BufferPool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Hands out real buffers and remembers which were given back with `freeNativeMemory`. */
internal class CountingFactory(
    private val onAllocate: (Int) -> Unit = {},
    private val releaseTwice: Boolean = false,
) : BufferFactory {
    private class Counted(
        val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        BufferWrapper {
        var freed = 0

        override fun wrapped(): PlatformBuffer = inner

        override fun freeNativeMemory() {
            freed++
            inner.freeNativeMemory()
        }
    }

    private val handed = mutableListOf<Counted>()
    val live: Int get() = handed.count { it.freed == 0 }
    val allocations: Int get() = handed.size

    /** What a caller that also releases on failure would do after the library already did. */
    fun releaseAll() = handed.forEach { it.freeNativeMemory() }

    override val allocatesNativeMemory: Boolean get() = BufferFactory.Default.allocatesNativeMemory

    override fun allocate(
        size: ByteCount,
        byteOrder: ByteOrder,
    ): PlatformBuffer {
        onAllocate(size.inWholeBytes.toInt())
        return Counted(BufferFactory.Default.allocate(size, byteOrder)).also { handed += it }
    }

    override fun wrap(
        array: ByteArray,
        byteOrder: ByteOrder,
    ): PlatformBuffer = Counted(BufferFactory.Default.wrap(array, byteOrder)).also { handed += it }
}

/**
 * Every way an open ends without a result hands the result buffer back to the factory it came from.
 */
class AeadOpenFailureTest {
    private val keyHex = "feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308"
    private val nonceHex = "cafebabefacedbaddecaf888"
    private val aad = "associated-context"
    private val message = "the quick brown fox jumps over the lazy dog"

    private fun copy(source: ReadBuffer): PlatformBuffer {
        val out = BufferFactory.Default.allocate(source.remaining().bytes)
        out.write(source.slice())
        out.resetForRead()
        return out
    }

    private fun flipLast(source: ReadBuffer): ReadBuffer {
        val c = copy(source)
        c[c.limit() - 1] = (c[c.limit() - 1].toInt() xor 1).toByte()
        return c
    }

    private class Algorithm(
        val name: String,
        val ops: AeadAsyncOps<AeadKey, AeadKey>,
        val key: AeadKey,
    )

    @Suppress("UNCHECKED_CAST")
    private fun algorithms(): List<Algorithm> {
        val list = mutableListOf<Algorithm>()
        list += Algorithm("AES-GCM", aesGcmAsyncOps() as AeadAsyncOps<AeadKey, AeadKey>, AesGcmKey.of(hexBuffer(keyHex)))
        chaChaPolyAsyncOrNull()?.let {
            list += Algorithm("ChaCha20-Poly1305", it as AeadAsyncOps<AeadKey, AeadKey>, ChaChaPolyKey.of(hexBuffer(keyHex)))
        }
        return list
    }

    private suspend fun Algorithm.sealFramed(): ReadBuffer = ops.seal(key, ascii(message), Aad.Of(ascii(aad)), BufferFactory.Default)

    private suspend fun Algorithm.sealNonce(): ReadBuffer =
        ops.sealWithNonce(key, hexBuffer(nonceHex), ascii(message), Aad.Of(ascii(aad)), BufferFactory.Default)

    private suspend fun Algorithm.open(
        sealed: ReadBuffer,
        factory: BufferFactory,
        withAad: String = aad,
    ): ReadBuffer = ops.open(sealed, key, Aad.Of(ascii(withAad)), factory)

    private suspend fun Algorithm.openNonce(
        nonce: ReadBuffer,
        ctTag: ReadBuffer,
        factory: BufferFactory,
        withAad: String = aad,
    ): ReadBuffer = ops.openWithNonce(nonce, ctTag, key, Aad.Of(ascii(withAad)), factory)

    @Test
    fun aWrongTagGivesTheResultBufferBack() =
        runTest {
            for (a in algorithms()) {
                val f = CountingFactory()
                assertFailsWith<VerificationFailed>(a.name) { a.open(flipLast(a.sealFramed()), f) }
                assertEquals(0, f.live, "${a.name}: open left ${f.live} of ${f.allocations} buffers unreleased")

                val g = CountingFactory()
                assertFailsWith<VerificationFailed>(a.name) { a.openNonce(hexBuffer(nonceHex), flipLast(a.sealNonce()), g) }
                assertEquals(0, g.live, "${a.name}: openWithNonce left ${g.live} of ${g.allocations} unreleased")
            }
        }

    @Test
    fun theBlockingOpensGiveTheResultBufferBackToo() {
        val aesOps = (CryptoCapabilities.aesGcm as? Aead.Blocking)?.ops
        val chaOps = (CryptoCapabilities.chaChaPoly as? OptionalAead.Blocking)?.ops
        if (aesOps != null) {
            blockingCase("AES-GCM", aesOps, AesGcmKey.of(hexBuffer(keyHex)))
        }
        if (chaOps != null) {
            blockingCase("ChaCha20-Poly1305", chaOps, ChaChaPolyKey.of(hexBuffer(keyHex)))
        }
    }

    private fun <K : AeadKey, S : K> blockingCase(
        name: String,
        ops: AeadBlockingOps<K, S>,
        key: S,
    ) {
        val sealed = ops.sealBlocking(key, ascii(message), Aad.Of(ascii(aad)), BufferFactory.Default)
        val f = CountingFactory()
        assertFailsWith<VerificationFailed>(name) { ops.openBlocking(flipLast(sealed), key, Aad.Of(ascii(aad)), f) }
        assertEquals(0, f.live, "$name: openBlocking left ${f.live} of ${f.allocations} unreleased")

        val ctTag = ops.sealWithNonceBlocking(key, hexBuffer(nonceHex), ascii(message), Aad.Of(ascii(aad)), BufferFactory.Default)
        val g = CountingFactory()
        assertFailsWith<VerificationFailed>(name) {
            ops.openWithNonceBlocking(hexBuffer(nonceHex), flipLast(ctTag), key, Aad.Of(ascii(aad)), g)
        }
        assertEquals(0, g.live, "$name: openWithNonceBlocking left ${g.live} of ${g.allocations} unreleased")
    }

    @Test
    fun aWrongAadOrNonceGivesTheResultBufferBack() =
        runTest {
            for (a in algorithms()) {
                val ctTag = a.sealNonce()
                val f = CountingFactory()
                assertFailsWith<VerificationFailed>(a.name) { a.openNonce(hexBuffer(nonceHex), copy(ctTag), f, withAad = "other") }
                assertEquals(0, f.live, "${a.name}: wrong AAD leaked ${f.live}")
                val g = CountingFactory()
                assertFailsWith<VerificationFailed>(a.name) { a.openNonce(hexBuffer("000000000000000000000000"), copy(ctTag), g) }
                assertEquals(0, g.live, "${a.name}: wrong nonce leaked ${g.live}")
            }
        }

    @Test
    fun inputTooShortLeavesNothingBehind() =
        runTest {
            for (a in algorithms()) {
                val f = CountingFactory()
                assertFailsWith<Throwable>(a.name) { a.open(hexBuffer("00112233"), f) }
                assertFailsWith<Throwable>(a.name) { a.openNonce(hexBuffer(nonceHex), hexBuffer("0011"), f) }
                assertEquals(0, f.live, "${a.name}: a short input left ${f.live} unreleased")
            }
        }

    @Test
    fun aKeyOfTheWrongSizeIsRefusedBeforeAnyAllocation() {
        val f = CountingFactory()
        assertFailsWith<IllegalArgumentException> { AesGcmKey.of(hexBuffer("00112233445566778899aabbccddeeff00"), f) }
        assertEquals(0, f.live)
    }

    @Test
    fun aFactoryThatThrowsLeavesNothingBehind() =
        runTest {
            for (a in algorithms()) {
                val sealed = a.sealFramed()
                val f = CountingFactory(onAllocate = { throw IllegalStateException("out of buffers") })
                assertFailsWith<IllegalStateException>(a.name) { a.open(sealed, f) }
                assertEquals(0, f.live, a.name)
            }
        }

    @Test
    fun cancellationAtTheAllocationLeavesNothingBehind() =
        runTest {
            for (a in algorithms()) {
                val sealed = a.sealFramed()
                val f = CountingFactory(onAllocate = { throw CancellationException("cancelled") })
                assertFailsWith<CancellationException>(a.name) { a.open(sealed, f) }
                assertEquals(0, f.live, a.name)
            }
        }

    @Test
    fun aClosedKeyGivesTheResultBufferBack() =
        runTest {
            for (a in algorithms()) {
                val sealed = a.sealFramed()
                (a.key as AutoCloseable).close()
                val f = CountingFactory()
                assertFailsWith<Throwable>(a.name) { a.open(sealed, f) }
                assertEquals(0, f.live, "${a.name}: a closed key left ${f.live} unreleased")
            }
        }

    /** A caller that wraps its factory and also releases on failure must not hurt anything: release is idempotent. */
    @Test
    fun releasingAgainAfterTheLibraryDidIsHarmless() =
        runTest {
            for (a in algorithms()) {
                val f = CountingFactory()
                assertFailsWith<VerificationFailed>(a.name) { a.open(flipLast(a.sealFramed()), f) }
                f.releaseAll()
                assertEquals(0, f.live, a.name)
                // the factory still serves working buffers afterwards
                assertEquals(message.length, a.open(a.sealFramed(), f).remaining(), a.name)
            }
        }

    /** Opening a pooled input reads views of it; once the caller releases the input, its chunk is back in the pool. */
    @Test
    fun aPooledInputGoesBackToItsPoolAfterOpenSucceedsOrFails() =
        runTest {
            for (a in algorithms()) {
                for (tamper in listOf(false, true)) {
                    val pool = BufferPool(maxPoolSize = 4, defaultBufferSize = 256.bytes)
                    val sealed = a.ops.seal(a.key, ascii(message), Aad.Of(ascii(aad)), pool)
                    val input = if (tamper) flipLastInPlace(sealed) else sealed
                    if (tamper) {
                        assertFailsWith<VerificationFailed>(a.name) { a.open(input, BufferFactory.Default) }
                    } else {
                        assertEquals(message.length, a.open(input, BufferFactory.Default).remaining(), a.name)
                    }
                    input.freeIfNeeded()
                    assertEquals(1, pool.stats().currentPoolSize, "${a.name} tamper=$tamper: the input chunk did not come back")
                }
            }
        }

    private fun flipLastInPlace(source: ReadBuffer): ReadBuffer {
        val buf = source as PlatformBuffer
        buf[buf.limit() - 1] = (buf[buf.limit() - 1].toInt() xor 1).toByte()
        return buf
    }
}
