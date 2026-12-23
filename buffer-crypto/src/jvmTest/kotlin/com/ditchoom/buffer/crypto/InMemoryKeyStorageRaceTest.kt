package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.toByteArray
import kotlinx.coroutines.runBlocking
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #468 with real threads, but ordered by hand-offs, not by luck: each test stops thread A at
 * the step where it has moved the stored buffer's cursor to its limit, runs thread B to the exact
 * step the interleaving needs, then lets A finish. Every wait has a generous ceiling so a step that
 * is never reached fails with its name; no wait decides the outcome.
 */
class InMemoryKeyStorageRaceTest {
    private val keyBytes = ByteArray(104) { (it * 7 + 3).toByte() }

    private fun key(): ReadBuffer =
        BufferFactory.Default.allocate(keyBytes.size.bytes).also {
            it.writeBytes(keyBytes, 0, keyBytes.size)
            it.resetForRead()
        }

    private fun Semaphore.await(step: String) {
        val reached = tryAcquire(CEILING_SECONDS, TimeUnit.SECONDS)
        assertTrue(reached, "never reached: $step")
    }

    private fun ReadBuffer.bytes(): ByteArray = slice().toByteArray()

    private class Outcome {
        @Volatile var value: ReadBuffer? = null

        @Volatile var failure: Throwable? = null
    }

    private fun Outcome.runGet(
        storage: InMemoryKeyStorage,
        alias: String,
    ) {
        try {
            value = runBlocking { storage.get(alias) }
        } catch (t: Throwable) {
            failure = t
        }
    }

    /**
     * B sizes its copy while A has the stored cursor at its limit (size 0), then A puts it back, then
     * B copies: the old code threw BufferOverflowException from the zero-size destination.
     */
    @Test
    fun readerThatSizedItsCopyWhileAnotherWasMidCopyDoesNotOverflow() {
        val aAtLimit = Semaphore(0)
        val bProgress = Semaphore(0)
        val aDone = Semaphore(0)
        lateinit var aThread: Thread
        lateinit var storage: InMemoryKeyStorage
        var armed = false
        val hooks =
            object : CopyHooks() {
                override fun afterWrite(buffer: PlatformBuffer) {
                    if (!armed || Thread.currentThread() !== aThread) return
                    armed = false
                    aAtLimit.release()
                    bProgress.await("B sized its copy, or finished")
                }

                override fun onAllocate(size: Int) {
                    if (armed || size != 0 || Thread.currentThread() === aThread) return
                    bProgress.release()
                    aDone.await("A finished its copy")
                }
            }
        val factory = HookedFactory(hooks)
        storage = InMemoryKeyStorage(factory)
        runBlocking { storage.put("k", key()) }
        val a = Outcome()
        val b = Outcome()
        armed = true
        aThread =
            thread(start = false) {
                a.runGet(storage, "k")
                aAtLimit.release() // a no-op for the wait if A already stopped at its limit
                aDone.release()
            }
        aThread.start() // only now: its first step compares itself with this variable
        aAtLimit.await("A has the stored cursor at its limit")
        b.runGet(storage, "k")
        bProgress.release()
        aThread.join(CEILING_SECONDS * 1000)

        assertNull(a.failure, "A threw: ${a.failure}")
        assertNull(b.failure, "B threw: ${b.failure}")
        assertContentEquals(keyBytes, assertNotNull(a.value).bytes(), "A")
        assertContentEquals(keyBytes, assertNotNull(b.value).bytes(), "B")
    }

    /**
     * B has checked there is something to copy; A moves the cursor to its limit; B saves the cursor
     * (the limit) as the place to restore; A puts it back; B restores the limit. The old code left
     * the stored entry with nothing remaining for every later read.
     */
    @Test
    fun stoppedReaderCannotStrandTheStoredEntryAtItsLimit() {
        val bChecked = Semaphore(0)
        val aAtLimit = Semaphore(0)
        val bProgress = Semaphore(0)
        val bAboutToRestore = Semaphore(0)
        val aDone = Semaphore(0)
        lateinit var aThread: Thread
        lateinit var bThread: Thread
        lateinit var factory: HookedFactory
        var armed = false
        var bRemainingCalls = 0
        val hooks =
            object : CopyHooks() {
                override fun afterRemaining(buffer: PlatformBuffer) {
                    if (!armed || Thread.currentThread() !== bThread || buffer !== factory.allocated.first()) return
                    // copyBuffer asks for the size first, then copyInto asks whether there is anything to copy.
                    if (++bRemainingCalls != 2) return
                    bChecked.release()
                    aAtLimit.await("A has the stored cursor at its limit")
                }

                override fun afterWrite(buffer: PlatformBuffer) {
                    if (!armed || Thread.currentThread() !== aThread || buffer === factory.allocated.first()) return
                    armed = false
                    aAtLimit.release()
                    bProgress.await("B saved the cursor, or finished")
                }

                override fun beforeSetPosition(buffer: PlatformBuffer) {
                    if (Thread.currentThread() !== bThread || buffer !== factory.allocated.first()) return
                    bProgress.release()
                    aDone.await("A put the cursor back")
                }
            }
        factory = HookedFactory(hooks)
        val storage = InMemoryKeyStorage(factory)
        runBlocking { storage.put("k", key()) }
        val a = Outcome()
        val b = Outcome()
        armed = true
        bThread =
            thread(start = false) {
                b.runGet(storage, "k")
                bProgress.release() // a no-op for the wait if B already released it at its restore step
            }
        bThread.start() // only now: its first step compares itself with this variable
        bChecked.await("B passed its check that there is something to copy")
        aThread =
            thread(start = false) {
                a.runGet(storage, "k")
                aAtLimit.release() // a no-op for the wait if A already stopped at its limit
                aDone.release()
            }
        aThread.start() // only now: its first step compares itself with this variable
        aThread.join(CEILING_SECONDS * 1000)
        bThread.join(CEILING_SECONDS * 1000)
        val later = Outcome().also { it.runGet(storage, "k") }

        assertNull(later.failure, "a later get threw: ${later.failure}")
        assertContentEquals(keyBytes, assertNotNull(later.value).bytes(), "a get after both finished")
        assertNull(a.failure, "A threw: ${a.failure}")
        assertNull(b.failure, "B threw: ${b.failure}")
        assertContentEquals(keyBytes, assertNotNull(a.value).bytes(), "A")
        assertContentEquals(keyBytes, assertNotNull(b.value).bytes(), "B")
    }

    private companion object {
        const val CEILING_SECONDS = 30L
    }
}
