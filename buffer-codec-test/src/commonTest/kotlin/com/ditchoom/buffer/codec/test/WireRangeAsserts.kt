package com.ditchoom.buffer.codec.test

import com.ditchoom.buffer.codec.WireSize
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Asserts [actual] runs from [min] bytes to [max] bytes ([max] null: no maximum) while leaving its `likely` hint
 * out of the comparison, which is an allocation guess and not part of the contract.
 */
fun assertRange(
    actual: WireSize,
    min: Long,
    max: Long?,
) {
    assertEquals(min, actual.min.inWholeBytes, "minimum of $actual")
    val actualMax =
        actual.fold(exact = { it.inWholeBytes }, atLeast = {
            _,
            _,
            ->
            null
        }, atMost = { m, _ -> m.inWholeBytes }, between = { _, m, _ -> m.inWholeBytes })
    assertEquals(max, actualMax, "maximum of $actual")
}

/** Asserts [actual] starts at [min] bytes and has some maximum; the maximum itself is a sum of declared limits, not the point of the test. */
fun assertBoundedFrom(
    actual: WireSize,
    min: Long,
) {
    assertEquals(min, actual.min.inWholeBytes, "minimum of $actual")
    val bounded = actual.fold(exact = { true }, atLeast = { _, _ -> false }, atMost = { _, _ -> true }, between = { _, _, _ -> true })
    assertTrue(bounded, "$actual should have a maximum")
}
