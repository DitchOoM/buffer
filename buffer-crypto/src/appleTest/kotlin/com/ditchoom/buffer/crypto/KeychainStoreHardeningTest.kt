@file:OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)

package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_AUTH
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_DENIED
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_DUPLICATE
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_INTERNAL
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_ERR_LOCKED
import com.ditchoom.buffer.crypto.cinterop.cryptokit.BCKS_OK
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_keychain_delete
import com.ditchoom.buffer.crypto.cinterop.cryptokit.bcks_keychain_migrate
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.test.runTest
import platform.Security.errSecSuccess
import platform.posix.time
import platform.posix.usleep
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.OsFamily
import kotlin.native.Platform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Keychain store's failure and concurrency contract: Enclave failures by family, a locked store open, add-only
 * writes, and keychain calls from many threads. How each keychain status is classified is in
 * [KeychainStatusClassificationTest]. A test that needs the keychain or the Enclave and cannot have it here says so
 * on stdout, and fails on a macOS CI run where the keychain refuses (see [keychainUnreachable]).
 */
class KeychainStoreHardeningTest {
    @Test
    fun aLockedOrUnentitledEnclaveOperationIsAKeyFailureNotAStoreFailure() {
        assertIs<HardwareKeyException.DeviceLocked>(enclaveGenerateFailure(BCKS_ERR_LOCKED))
        assertIs<HardwareKeyException.AccessDenied>(enclaveGenerateFailure(BCKS_ERR_DENIED))
        assertIs<HardwareKeyException.SecureElementUnavailable>(enclaveGenerateFailure(BCKS_ERR_INTERNAL))
        assertIs<HardwareKeyException.SecureElementUnavailable>(enclaveGenerateFailure(BCKS_ERR_AUTH))
        assertIs<HardwareKeyException.DeviceLocked>(enclaveSignFailure(BCKS_ERR_LOCKED))
        assertIs<HardwareKeyException.DeviceLocked>(enclaveAgreeFailure(BCKS_ERR_LOCKED))
    }

    @Test
    fun aStoreOpenedOnALockedDeviceIsDeviceLocked() =
        runTest {
            val probe = enclaveProbeOf(BCKS_ERR_LOCKED)
            assertIs<Settlement.ThisCallOnly<EnclaveProbe>>(probe, "asked again after the unlock")
            val store = RetryingKeyStore { openAppleKeychainStore("bcks-probe-locked", probe.value) }
            assertFailsWith<KeyStoreException.DeviceLocked> { store.aliases() }
        }

    @Test
    fun eachEnclaveProbeRefusalHasItsOwnFinding() {
        fun findingOf(probe: EnclaveProbe) = assertIs<ProtectedKeyResolution.Refused>(enclaveResolution(probe)).finding
        assertEquals(CapabilityFinding.Enclave.NotPresent, findingOf(EnclaveProbe.NotPresent))
        assertEquals(CapabilityFinding.Enclave.NotEntitled, findingOf(EnclaveProbe.NotEntitled))
        assertEquals(CapabilityFinding.Enclave.DeviceLocked, findingOf(EnclaveProbe.Locked))
        assertEquals(CapabilityFinding.Enclave.ProbeFailed, findingOf(EnclaveProbe.Refused))
        assertIs<ProtectedKeyResolution.Available>(enclaveResolution(EnclaveProbe.Usable))
    }

    /** A caller told the device is locked retries after the unlock, and that retry probes again at once. */
    @Test
    fun aLockedProbeIsAskedAgainOnTheNextCall() {
        var status = BCKS_ERR_LOCKED
        var probes = 0
        val probe =
            SettlingLazy(PROBE_RETRY_AFTER, kotlin.time.TestTimeSource()) {
                probes++
                enclaveProbeOf(status)
            }
        assertEquals(EnclaveProbe.Locked, probe.get())
        status = BCKS_OK
        assertEquals(EnclaveProbe.Usable, probe.get(), "the unlocked device is probed again, not held locked")
        assertEquals(2, probes)
    }

    /** Needs the Enclave (the store mints Enclave keys); bounded in real time on threads of its own. */
    @Test
    fun fourEnclaveStoresRacingToCreateOneAliasEndWithOneKey() =
        runTest(timeout = TEST_BUDGET) {
            if (enclaveUnusable("fourEnclaveStoresRacingToCreateOneAliasEndWithOneKey")) return@runTest
            val name = "bcks-race-${kotlin.random.Random.nextInt(Int.MAX_VALUE)}"
            withKeychainItems(name, listOf("one")) {
                val keys =
                    onOwnThreads(STORE_RACERS, KEYCHAIN_BUDGET, "four concurrent get-or-generates") {
                        CryptoCapabilities
                            .keyStore(KeyStoreConfig(name = name))
                            .getOrGenerateSigning("one", SignatureScheme.EcdsaP256)
                    }
                val stored = assertNotNull(CryptoCapabilities.keyStore(KeyStoreConfig(name = name)).loadSigning("one"))
                val expected = stored.verifyKey.exportEncoded().toHexForTest()
                keys.forEach { key ->
                    assertEquals(expected, key.verifyKey.exportEncoded().toHexForTest(), "each racer holds it")
                }
            }
        }

    /**
     * Adds, reads and deletes from many threads at once: the call mix that deadlocks inside the macOS file keychain
     * when two calls run concurrently (an add holds the keychain lock and waits for an item's, a read holds the item's
     * and waits for the keychain's). The racers have [KEYCHAIN_THREADS] threads of their own and the bound is kept off
     * them, so a deadlock fails in bounded time on any host.
     */
    @Test
    fun keychainCallsFromManyThreadsAllFinish() =
        runTest(timeout = TEST_BUDGET) {
            if (keychainUnreachable("keychainCallsFromManyThreadsAllFinish")) return@runTest
            val service = "bcks-threads-${kotlin.random.Random.nextInt(Int.MAX_VALUE)}"
            withKeychainItems(service, listOf(SHARED_ACCOUNT)) {
                onOwnThreads(KEYCHAIN_THREADS, KEYCHAIN_BUDGET, "keychain calls") { worker ->
                    // Every worker contends on one item: reads land on an item another is adding.
                    repeat(KEYCHAIN_ROUNDS) { round ->
                        putByte(service, FIRST, SHARED_ACCOUNT)
                        getStatus(service, SHARED_ACCOUNT)
                        if ((round + worker) % 2 == 0) bcks_keychain_delete(service, SHARED_ACCOUNT)
                    }
                }
            }
        }

    /** The add-only write is what lets a racing get-or-generate keep the first key. Needs only the keychain. */
    @Test
    fun aPutNeverReplacesTheRecordAlreadyUnderAnAlias() =
        runTest(timeout = TEST_BUDGET) {
            if (keychainUnreachable("aPutNeverReplacesTheRecordAlreadyUnderAnAlias")) return@runTest
            val service = "bcks-put-${kotlin.random.Random.nextInt(Int.MAX_VALUE)}"
            withKeychainItems(service, listOf("one")) {
                onOwnThreads(1, KEYCHAIN_BUDGET, "add-only put") {
                    val first = putByte(service, FIRST)
                    assertEquals(BCKS_OK, first, "first put status $first")
                    val second = putByte(service, SECOND)
                    assertEquals(BCKS_ERR_DUPLICATE, second, "second put status $second")
                    assertEquals(FIRST, readByte(service))
                }
            }
        }

    /**
     * The macOS file keychain stores no protection class, so there is nothing to move there, while an update rewrites
     * the item on every call. That an earlier-class item is moved is shown only by the data protection keychain on a
     * device.
     */
    @Test
    fun onMacOsTheClassMoveRewritesNoItem() =
        runTest(timeout = TEST_BUDGET) {
            if (Platform.osFamily != OsFamily.MACOSX) return@runTest
            if (keychainUnreachable("onMacOsTheClassMoveRewritesNoItem")) return@runTest
            val service = "bcks-migrate-${kotlin.random.Random.nextInt(Int.MAX_VALUE)}"
            withKeychainItems(service, listOf("one")) {
                onOwnThreads(1, KEYCHAIN_BUDGET, "class move") {
                    assertEquals(errSecSuccess, addUnderEarlierClass(service, "one"))
                    val written = modifiedAt(service, "one")
                    // The keychain records whole seconds: a rewrite within the same one would not show.
                    while (time(null) <= written) usleep(CLOCK_POLL_US)
                    assertEquals(BCKS_OK, bcks_keychain_migrate(service))
                    assertEquals(written, modifiedAt(service, "one"), "the move rewrote the item")
                }
            }
        }

    @Test
    fun aRefusedEnclaveProbeIsTypedAndNeverASoftwareStore() =
        runTest {
            val unentitled =
                RetryingKeyStore { openAppleKeychainStore("bcks-probe-refused", EnclaveProbe.NotEntitled) }
            assertFailsWith<KeyStoreException.AccessDenied> { unentitled.aliases() }

            val refused = RetryingKeyStore { openAppleKeychainStore("bcks-probe-refused", EnclaveProbe.Refused) }
            assertTrue(assertFailsWith<KeyStoreException.StorageFailure> { refused.aliases() }.retryable)

            assertIs<Settlement.Settled<EnclaveProbe>>(enclaveProbeOf(BCKS_ERR_DENIED))
            assertIs<Settlement.Settled<EnclaveProbe>>(enclaveProbeOf(BCKS_OK))
            assertIs<Settlement.Unsettled<EnclaveProbe>>(
                enclaveProbeOf(BCKS_ERR_INTERNAL),
                "a refused probe is asked again",
            )
        }

    private companion object {
        const val BYTE_MASK = 0xFF
        const val FIRST: Byte = 1
        const val SECOND: Byte = 2
        const val HEX = 16

        // The reach probe, the work and the cleanup are each bounded by KEYCHAIN_BUDGET.
        val TEST_BUDGET = KEYCHAIN_BUDGET * 4
        const val CLOCK_POLL_US = 50_000u
        const val KEYCHAIN_THREADS = 8
        const val STORE_RACERS = 4
        const val KEYCHAIN_ROUNDS = 50
        const val SHARED_ACCOUNT = "shared"
    }

    private fun com.ditchoom.buffer.ReadBuffer.toHexForTest(): String =
        (0 until remaining()).joinToString("") { i ->
            (get(position() + i).toInt() and BYTE_MASK).toString(HEX).padStart(2, '0')
        }
}
