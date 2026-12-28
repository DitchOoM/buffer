package com.ditchoom.buffer.crypto

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** What an agreement probe's answer tells a caller, and what happens to a value its caller was cancelled out of. */
class AgreementSupportTest {
    /** Only the element's own no is an algorithm it cannot hold; a probe that failed is reported as that failure. */
    @Test
    fun onlyTheElementsOwnNoIsNotEligible() {
        AgreementSupport.Supported.requireSupported()
        assertFailsWith<HardwareKeyException.AlgorithmNotEligible> { AgreementSupport.NotSupported.requireSupported() }
        assertFailsWith<HardwareKeyException.DeviceLocked> { AgreementSupport.DeviceLocked.requireSupported() }
        val undecided =
            assertFailsWith<HardwareKeyException.TransientHardwareFailure> {
                AgreementSupport.Undecided.requireSupported()
            }
        assertTrue(undecided.retryable)
    }

    /** `requireTier` reports what the backend refused with, not that the algorithm is one it cannot hold. */
    @Test
    fun aTierAssertionSurfacesAProbeThatCouldNotAnswer() {
        val undecided =
            object : KeyProvider by SoftwareKeyProvider {
                override fun eligible(alg: ProtectedKeyAlgorithm): Boolean = AgreementSupport.DeviceLocked.supported

                override fun custodyFor(alg: ProtectedKeyAlgorithm): KeyCustody {
                    AgreementSupport.DeviceLocked.requireSupported()
                    return KeyCustody.NonExportable.Hardware(dedicatedSecureElement = true)
                }
            }
        assertFailsWith<HardwareKeyException.DeviceLocked> {
            undecided.requireTier(ProtectedKeyAlgorithm.EcdhP256, CustodyTier.Hardware)
        }
    }

    /** The release may be a slow keystore call, so it runs where the work ran, not on the cancelled caller's thread. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aValueItsCallerWasCancelledOutOfIsReleasedWhereItWasMade() =
        runTest {
            val worker = MarkingDispatcher(StandardTestDispatcher(testScheduler))
            val releasedOnWorker = mutableListOf<Boolean>()
            lateinit var caller: Job
            caller =
                launch {
                    withContextReleasingOnCancel<String>(worker, release = { releasedOnWorker += worker.running }) {
                        caller.cancel()
                        "made"
                    }
                }
            caller.join()
            assertTrue(caller.isCancelled)
            assertEquals(listOf(true), releasedOnWorker)
        }

    @Test
    fun aValueItsCallerReceivesIsNotReleased() =
        runTest {
            var released = 0
            val made = withContextReleasingOnCancel(StandardTestDispatcher(testScheduler), { released++ }) { "made" }
            assertEquals("made", made)
            assertEquals(0, released)
        }

    /** Runs on [inner], and says while it does. */
    private class MarkingDispatcher(
        private val inner: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var running = false
            private set

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) = inner.dispatch(
            context,
            Runnable {
                running = true
                try {
                    block.run()
                } finally {
                    running = false
                }
            },
        )
    }
}
