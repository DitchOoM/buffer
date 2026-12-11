package com.ditchoom.buffer.codec

import org.jetbrains.lincheck.LincheckAssertionError
import org.jetbrains.lincheck.datastructures.ModelCheckingOptions
import org.jetbrains.lincheck.datastructures.Operation
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * Proves Lincheck's instrumentation is live in this module by model checking a counter that is definitely broken
 * and asserting that it is caught. Lincheck fails open (a class it cannot transform runs uninstrumented and the
 * run passes), so every other Lincheck result here is void until this passes.
 */
class LincheckHarnessProbe {
    private var counter = 0

    @Operation
    fun increment(): Int = ++counter

    @Operation
    fun get(): Int = counter

    @Test
    fun lincheckDetectsAGuaranteedRace() {
        assertFailsWith<LincheckAssertionError>(
            "Lincheck passed a non-atomic counter under 2 concurrent incrementers: its instrumentation is inert. " +
                "Check stderr for 'Unable to transform' and that no coverage agent is attached to this task's JVM.",
        ) {
            ModelCheckingOptions()
                .threads(2)
                .actorsPerThread(2)
                .check(this::class)
        }
    }
}
