package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.bytes
import com.ditchoom.buffer.toByteArray
import org.jetbrains.lincheck.datastructures.IntGen
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import org.jetbrains.lincheck.datastructures.Param
import kotlin.test.Test

/**
 * Model checks [InMemoryKeyStorage] (issue #468): [InMemoryKeyStorage.put], [InMemoryKeyStorage.get],
 * [InMemoryKeyStorage.delete] and [InMemoryKeyStorage.aliases] from two threads must behave as if they
 * ran one after another in some order. Every `get` must return the whole value last put under its alias
 * (never an empty or short one, never an exception), whatever the other thread was doing.
 */
@Param(name = "alias", gen = IntGen::class, conf = "0:1")
@Param(name = "value", gen = IntGen::class, conf = "0:1")
class InMemoryKeyStorageLincheckTest {
    private val storage = InMemoryKeyStorage()

    private fun value(id: Int) = ByteArray(SIZE) { (it + id * 64).toByte() }

    @Operation
    fun put(
        @Param(name = "alias") alias: Int,
        @Param(name = "value") value: Int,
    ) {
        val source =
            BufferFactory.Default.allocate(SIZE.bytes).also {
                it.writeBytes(value(value), 0, SIZE)
                it.resetForRead()
            }
        runNow { storage.put("k$alias", source) }
    }

    @Operation
    fun get(
        @Param(name = "alias") alias: Int,
    ): String? = runNow { storage.get("k$alias") }?.slice()?.toByteArray()?.joinToString(",")

    @Operation
    fun delete(
        @Param(name = "alias") alias: Int,
    ): Boolean = runNow { storage.delete("k$alias") }

    @Operation
    fun aliases(): List<String> = runNow { storage.aliases() }.sorted()

    @Test
    fun linearizable() =
        ModelCheckingOptions()
            .threads(2)
            .actorsPerThread(3)
            .iterations(30)
            .invocationsPerIteration(1_000)
            .check(this::class)

    private companion object {
        const val SIZE = 16
    }
}
