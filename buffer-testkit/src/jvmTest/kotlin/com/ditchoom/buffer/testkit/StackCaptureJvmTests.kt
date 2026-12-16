package com.ditchoom.buffer.testkit

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.bytes
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class StackCaptureJvmTests {
    private fun takesABuffer(factory: BufferFactory) = factory.allocate(8.bytes)

    @Test
    fun theReportNamesTheCodeThatTookTheBuffer() {
        val failure = assertFailsWith<LeakDetected> { leakChecked { takesABuffer(it.factory) } }
        val origin =
            assertIs<Origin.Stack>(
                failure.report.leaked
                    .single()
                    .handles
                    .single()
                    .origin,
            )
        assertTrue(origin.frames.first().contains("takesABuffer"), origin.toString())
        assertTrue(origin.frames.size <= 12)
        assertTrue(failure.message!!.contains("takesABuffer"))
    }

    @Test
    fun fullCaptureKeepsMoreThanTheSiteFrames() {
        val failure = assertFailsWith<LeakDetected> { leakChecked(capture = Capture.Full) { takesABuffer(it.factory) } }
        val origin =
            assertIs<Origin.Stack>(
                failure.report.leaked
                    .single()
                    .handles
                    .single()
                    .origin,
            )
        assertTrue(origin.frames.any { it.contains("LeakCheck") || it.contains("StackCaptureJvmTests") })
    }
}
