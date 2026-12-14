package com.ditchoom.buffer.codec

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.KiB
import com.ditchoom.buffer.MiB
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.managed
import com.ditchoom.buffer.pool.BufferPool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.fail

/** Pooled links an [Encoded] holds are returned to the pool exactly once, whoever releases and whenever. */
class EncodedOwnershipTest {
    /** Idle links in the shared pool once [links] of them have been through it, so a leak or a double return shows. */
    private fun idleLinks(links: Int = 12): Int {
        repeat(2) {
            val warm = ArrayList<Encoded>()
            repeat(links) { warm += LongRunCodec.encodeOwned(2_000) }
            warm.forEach { it.close() }
        }
        return BufferPool.io.stats().currentPoolSize
    }

    @Test
    fun aSmallValueIsSingleAndALargeOneIsAChainOfTheSameBytes() {
        LongRunCodec.encodeOwned(3).use { single ->
            assertEquals(25.bytes, single.size)
            single.fold(single = { }, chain = { fail("one run was reported as $it links") })
        }
        LongRunCodec.encodeOwned(20_000).use { chain ->
            assertEquals((1 + 8 * 20_000).bytes, chain.size)
            val links = chain.fold(single = { fail("several links were reported as one run") }, chain = { it })
            assertTrue(links > 1)
            var runs = 0
            chain.forEachLink { runs++ }
            assertEquals(links, runs)
        }
    }

    @Test
    fun theBytesAreTheValueWhereverTheLinksSplit() {
        val count = 20_000 // 160_001 bytes: three 64 KiB runs, the longs falling at every alignment against a link end
        LongRunCodec.encodeOwned(count).use { encoded ->
            val copy: PlatformBuffer = BufferFactory.managed().allocate(encoded.size.toIntOrThrow().bytes)
            encoded.copyTo(copy)
            copy.resetForRead()
            assertEquals(0x5A, copy.readByte().toInt())
            for (i in 0 until count) {
                val read = copy.readLong()
                if (read != i.toLong()) throw AssertionError("long $i read back as $read")
            }
            assertEquals(0, copy.remaining())
        }
    }

    @Test
    fun aLengthPrefixIsBackfilledIntoItsEarlierLinkAfterTheBodyFilledLaterOnes() {
        val body = 150_000
        BackfilledPrefixCodec.encodeOwned(body).use { encoded ->
            encoded.fold(single = { fail("a 150 KB body is several links") }, chain = { })
            val copy = BufferFactory.managed().allocate(encoded.size.toIntOrThrow().bytes)
            encoded.copyTo(copy)
            copy.resetForRead()
            assertEquals(body, copy.readInt())
            for (i in 0 until body) {
                val read = copy.readByte()
                if (read != (i % 251).toByte()) throw AssertionError("body byte $i read back as $read")
            }
        }
    }

    @Test
    fun aMessageOverTheBudgetIsTooLargeWithItsCountsAndKeepsNothing() {
        val idle = idleLinks()
        val over = assertFailsWith<EncodeTooLargeException> { LongRunCodec.encodeOwned(20_000, budget = 64.KiB) }
        assertEquals(64.KiB, over.limit)
        assertEquals((1 + 8 * 20_000).bytes, over.needed)
        assertEquals(idle, BufferPool.io.stats().currentPoolSize)
    }

    @Test
    fun theDefaultBudgetIsOneMebibyte() {
        assertEquals(1.MiB, DEFAULT_MESSAGE_BUDGET)
        val over = assertFailsWith<EncodeTooLargeException> { FillerCodec(WireSize.atLeast(0.bytes)).encodeOwned(1.MiB.toIntOrThrow() + 1) }
        assertEquals(1.MiB, over.limit)
        assertEquals(1.MiB + 1.bytes, over.needed)
        FillerCodec(WireSize.atLeast(0.bytes)).encodeOwned(1.MiB.toIntOrThrow()).use { assertEquals(1.MiB, it.size) }
    }

    @Test
    fun aValueWhoseMinimumIsOverTheBudgetIsRefusedWithoutEncoding() {
        val codec = FillerCodec(WireSize.atLeast(2.MiB))
        val over = assertFailsWith<EncodeTooLargeException> { codec.encodeOwned(10) }
        assertEquals(2.MiB, over.needed)
        assertEquals(0, codec.encodes)
    }

    @Test
    fun anEncoderFailureReturnsTheLinksBeforeItEscapes() {
        val idle = idleLinks()
        val codec = FailingCodec(failAfter = 20_000)
        assertFailsWith<IllegalStateException> { codec.encodeOwned(0) }
        assertEquals(1, codec.encodes)
        assertEquals(idle, BufferPool.io.stats().currentPoolSize)
    }

    @Test
    fun closeReturnsTheLinksOnceHoweverOftenItIsCalled() {
        val idle = idleLinks()
        val encoded = LongRunCodec.encodeOwned(20_000)
        assertTrue(BufferPool.io.stats().currentPoolSize < idle)
        encoded.close()
        encoded.close()
        assertEquals(Encoded.Ownership.Released, encoded.ownership)
        assertEquals(idle, BufferPool.io.stats().currentPoolSize)
    }

    @Test
    fun theEncoderOwnsThenTheConsumerThenNobody() {
        val encoded = LongRunCodec.encodeOwned(10)
        assertEquals(Encoded.Ownership.Encoder, encoded.ownership)
        encoded.handOff()
        assertEquals(Encoded.Ownership.Consumer, encoded.ownership)
        assertEquals(Encoded.Ownership.Consumer, assertFailsWith<EncodedOwnershipException> { encoded.handOff() }.actual)
        encoded.close()
        assertEquals(Encoded.Ownership.Released, encoded.ownership)
        assertEquals(Encoded.Ownership.Released, assertFailsWith<EncodedOwnershipException> { encoded.handOff() }.actual)
    }

    @Test
    fun aStaleHandleNeverReadsOrReleasesTheMessageThatReusedItsSlot() {
        val idle = idleLinks()
        val stale = LongRunCodec.encodeOwned(10)
        stale.close()
        // The freed slot is the first one a new message is given, under a new generation.
        val reused = LongRunCodec.encodeOwned(20)
        assertEquals(Encoded.Ownership.Released, stale.ownership)
        assertEquals(Encoded.Ownership.Encoder, reused.ownership)
        assertFailsWith<EncodedReleasedException> { stale.forEachLink { } }
        assertFailsWith<EncodedReleasedException> { stale.size }
        assertEquals(Encoded.Ownership.Released, assertFailsWith<EncodedOwnershipException> { stale.handOff() }.actual)
        stale.close()
        assertEquals(Encoded.Ownership.Encoder, reused.ownership)
        assertEquals(161.bytes, reused.size)
        reused.close()
        assertEquals(idle, BufferPool.io.stats().currentPoolSize)
    }

    @Test
    fun manySlotsHeldAtOnceAreEachTheirOwnMessage() {
        val held = List(40) { LongRunCodec.encodeOwned(it) } // past the table's first capacity
        held.forEachIndexed { i, encoded -> assertEquals((1 + 8 * i).bytes, encoded.size) }
        held.forEach { it.close() }
        held.forEach { assertEquals(Encoded.Ownership.Released, it.ownership) }
    }

    @Test
    fun useAfterReleaseIsATypedFailureNotAReadOfRecycledMemory() {
        val encoded = LongRunCodec.encodeOwned(10)
        encoded.close()
        assertFailsWith<EncodedReleasedException> { encoded.forEachLink { } }
        assertFailsWith<EncodedReleasedException> { encoded.copyTo(BufferFactory.managed().allocate(64.bytes)) }
    }

    // ===== Forced interleavings: the producer and the consumer are stopped at named points =====

    /** Where a send is stopped, and what is done to it there. */
    private enum class StopPoint { BeforeHandOff, InTheChannel, WhileTheConsumerHoldsIt }

    private fun runStopped(point: StopPoint) =
        runTest {
            val idle = idleLinks()
            val encoded = LongRunCodec.encodeOwned(20_000)
            val queue = Channel<Encoded>(Channel.RENDEZVOUS, onUndeliveredElement = { it.close() })
            val atStop = CompletableDeferred<Unit>()
            val never = CompletableDeferred<Unit>()
            val producer =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    try {
                        if (point == StopPoint.BeforeHandOff) {
                            atStop.complete(Unit)
                            never.await()
                        }
                        encoded.handOff()
                        queue.send(encoded)
                    } finally {
                        // The encoder's cleanup does not know whether the consumer already has it.
                        if (encoded.ownership == Encoded.Ownership.Encoder) encoded.close()
                    }
                }
            val consumer =
                launch(start = CoroutineStart.UNDISPATCHED) {
                    if (point == StopPoint.InTheChannel) {
                        atStop.complete(Unit)
                        never.await()
                    }
                    val got = queue.receive()
                    try {
                        if (point == StopPoint.WhileTheConsumerHoldsIt) {
                            atStop.complete(Unit)
                            never.await()
                        }
                    } finally {
                        got.close()
                    }
                }
            atStop.await()
            producer.cancel()
            consumer.cancel()
            producer.join()
            consumer.join()
            queue.close()
            // The element a rendezvous send was parked on is undelivered: its callback closed it.
            encoded.close()
            assertEquals(Encoded.Ownership.Released, encoded.ownership)
            assertEquals(idle, BufferPool.io.stats().currentPoolSize, "released once at $point")
        }

    @Test
    fun cancelledBeforeTheHandOffTheEncoderReleasesOnce() = runStopped(StopPoint.BeforeHandOff)

    @Test
    fun cancelledWhileSentButNotReceivedTheChannelReleasesOnce() = runStopped(StopPoint.InTheChannel)

    @Test
    fun cancelledWhileTheConsumerHoldsItTheConsumerReleasesOnce() = runStopped(StopPoint.WhileTheConsumerHoldsIt)

    @Test
    fun aDeliveredMessageIsReleasedOnceByTheConsumerAndTheSecondCloseIsHarmless() =
        runTest {
            val idle = idleLinks()
            val queue = Channel<Encoded>(1)
            val encoded = LongRunCodec.encodeOwned(20_000)
            encoded.handOff()
            queue.send(encoded)
            val got = queue.receive()
            assertEquals(encoded, got)
            got.close()
            encoded.close()
            assertEquals(idle, BufferPool.io.stats().currentPoolSize)
        }

    @Test
    fun aPreparedMessageIsHeldUntilClosedAndWritesIdenticalBytesEveryTime() {
        val idle = idleLinks()
        val prepared = LongRunCodec.prepare(20_000)
        assertEquals((1 + 8 * 20_000).bytes, prepared.size)
        val first = BufferFactory.managed().allocate(prepared.size.toIntOrThrow().bytes)
        val second = BufferFactory.managed().allocate(prepared.size.toIntOrThrow().bytes)
        prepared.writeTo(first)
        prepared.writeTo(second)
        first.resetForRead()
        second.resetForRead()
        assertEquals(first.readByteArray(first.remaining()).toList(), second.readByteArray(second.remaining()).toList())
        var viaLinks = 0
        prepared.forEachLink { viaLinks += it.remaining() }
        assertEquals(prepared.size.toIntOrThrow(), viaLinks)
        assertTrue(BufferPool.io.stats().currentPoolSize < idle)
        prepared.close()
        prepared.close()
        assertEquals(idle, BufferPool.io.stats().currentPoolSize)
        assertFailsWith<EncodedReleasedException> { prepared.writeTo(first) }
        assertFailsWith<EncodedReleasedException> { prepared.forEachLink { } }
    }

    @Test
    fun aPreparedMessageOverTheBudgetIsRefusedTyped() {
        assertFailsWith<EncodeTooLargeException> { LongRunCodec.prepare(200_000, budget = 100.KiB) }
    }
}
