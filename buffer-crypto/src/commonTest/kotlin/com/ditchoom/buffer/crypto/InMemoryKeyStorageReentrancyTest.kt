package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.toByteArray
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Issue #468, replayed in one fixed order with no threads: a second caller runs inside the first
 * caller's copy, at the exact step where the first one has moved the stored buffer's cursor to its
 * limit. On the old code that step is where the second caller saw an empty key, and where the
 * stored entry could be left empty for good.
 */
class InMemoryKeyStorageReentrancyTest {
    private val keyBytes = ByteArray(KEY_SIZE) { (it * 7 + 3).toByte() }

    private fun key(): ReadBuffer =
        BufferFactory.Default.allocate(KEY_SIZE.bytes).also {
            it.writeBytes(keyBytes, 0, keyBytes.size)
            it.resetForRead()
        }

    private fun ReadBuffer?.hex(): String =
        assertNotNull(
            this,
            "get returned null",
        ).slice().toByteArray().joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private val expected = keyBytes.joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }

    private class Rig(
        val onWriteDone: Rig.(PlatformBuffer) -> Unit,
    ) : CopyHooks() {
        val factory = HookedFactory(this)
        var armed = false
        val storage = InMemoryKeyStorage(factory)

        // The stop point is "this get is partway through its copy": the bulk write has just moved the
        // stored cursor (old code), or the copy has read half of the stored bytes by index (new code).
        override fun afterWrite(buffer: PlatformBuffer) {
            if (!armed || buffer === factory.allocated.first()) return
            armed = false
            onWriteDone(buffer)
        }

        override fun afterGet(
            buffer: PlatformBuffer,
            index: Int,
        ) {
            if (!armed || buffer !== factory.allocated.first() || index < KEY_SIZE / 2) return
            armed = false
            onWriteDone(buffer)
        }
    }

    @Test
    fun aGetInsideAnotherGetsCopyStillReturnsTheWholeKey() =
        runTest {
            var nested: ReadBuffer? = null
            val rig = Rig { nested = runNow { storage.get("k") } }
            rig.storage.put("k", key())
            rig.armed = true
            val outer = rig.storage.get("k")
            assertEquals(expected, outer.hex(), "outer get")
            assertEquals(expected, nested.hex(), "get that ran inside the other get's copy")
            assertEquals(expected, rig.storage.get("k").hex(), "the stored entry must be unchanged for later reads")
        }

    @Test
    fun aGetInsideAnotherGetsCopyDoesNotThrow() =
        runTest {
            var failure: Throwable? = null
            val rig =
                Rig {
                    try {
                        runNow { storage.get("k") }
                    } catch (t: Throwable) {
                        failure = t
                    }
                }
            rig.storage.put("k", key())
            rig.armed = true
            rig.storage.get("k")
            assertNull(failure, "a get that ran inside another get's copy threw: $failure")
        }

    @Test
    fun putDeleteAndAliasesInsideAGetsCopyDoNotDisturbIt() =
        runTest {
            var aliasesSeen: Set<String>? = null
            var deleted: Boolean? = null
            val rig =
                Rig {
                    runNow { storage.put("other", key()) }
                    deleted = runNow { storage.delete("k") }
                    aliasesSeen = runNow { storage.aliases() }
                }
            rig.storage.put("k", key())
            rig.armed = true
            val outer = rig.storage.get("k")
            assertEquals(expected, outer.hex(), "the get that was already copying still returns the whole key")
            assertEquals(true, deleted)
            assertEquals(setOf("other"), aliasesSeen)
            assertNull(rig.storage.get("k"))
            assertEquals(expected, rig.storage.get("other").hex())
            assertFalse(rig.storage.delete("k"))
            assertTrue(rig.storage.delete("other"))
        }
}

private const val KEY_SIZE = 104
