package com.ditchoom.buffer.crypto

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

/**
 * What a secure element's key-agreement probe found. Only [Supported] makes agreement eligible; [NotSupported] is the
 * element's answer, while [DeviceLocked] and [Undecided] are this probe's failure, which a caller is told as such
 * rather than as an algorithm the element cannot hold.
 */
internal sealed interface AgreementSupport {
    data object Supported : AgreementSupport

    /** No agreement for this call, for the reason its [failure] gives. */
    sealed interface Unavailable : AgreementSupport {
        fun failure(): HardwareKeyException
    }

    /** The element answered: it does not perform this agreement in secure hardware. */
    data object NotSupported : Unavailable {
        override fun failure() = HardwareKeyException.AlgorithmNotEligible()
    }

    /** The probe was refused because the device is locked; asked again on the next call. */
    data object DeviceLocked : Unavailable {
        override fun failure() = HardwareKeyException.DeviceLocked()
    }

    /** The probe failed in a way that says nothing about the element; asked again after the probe window. */
    data object Undecided : Unavailable {
        override fun failure() = HardwareKeyException.TransientHardwareFailure(retryable = true)
    }
}

internal val AgreementSupport.supported: Boolean get() = this == AgreementSupport.Supported

/** Returns when agreement is [AgreementSupport.Supported]; otherwise throws what the caller should act on. */
internal fun AgreementSupport.requireSupported() {
    when (this) {
        AgreementSupport.Supported -> Unit
        is AgreementSupport.Unavailable -> throw failure()
    }
}

/** A provider whose eligibility is probed: the probe can fail to answer, where [KeyProvider.eligible] only says no. */
internal interface ProbedEligibility {
    /**
     * Returns when a key for [alg] can be generated. Otherwise throws [HardwareKeyException.AlgorithmNotEligible] for
     * an algorithm the element cannot hold, or the probe's own failure while it has no answer.
     */
    fun requireEligible(alg: ProtectedKeyAlgorithm)
}

/** What [withContextReleasingOnCancel]'s block came to by the time its caller was cancelled. */
private sealed interface Production<out T> {
    data object Unfinished : Production<Nothing>

    class Made<T>(
        val value: T,
    ) : Production<T>
}

/**
 * [withContext], except that when the caller is cancelled while [block] runs to completion, so that [withContext]
 * throws [CancellationException] instead of returning, the value [block] produced is passed to [release] rather than
 * dropped. [release] runs on [context] like [block], since it may be as slow; the cancelled caller waits for it.
 */
@OptIn(ExperimentalAtomicApi::class)
internal suspend fun <T> withContextReleasingOnCancel(
    context: CoroutineContext,
    release: (T) -> Unit,
    block: suspend CoroutineScope.() -> T,
): T {
    val production = AtomicReference<Production<T>>(Production.Unfinished)
    try {
        return withContext(context) { block().also { production.store(Production.Made(it)) } }
    } catch (e: CancellationException) {
        when (val made = production.load()) {
            Production.Unfinished -> Unit
            is Production.Made -> withContext(NonCancellable + context) { release(made.value) }
        }
        throw e
    }
}
