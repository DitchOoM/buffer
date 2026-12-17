package com.ditchoom.buffer.crypto

import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.crypto.CryptoTestVectors.hexBuffer
import com.ditchoom.buffer.toByteArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * `getOrGenerate*` is "is it stored? no: generate and persist". Without one critical section two callers
 * of one new alias each generated a key and the last persist won, so the other caller held a key that was
 * not stored and lost it at restart. Each test stops the first caller inside the storage (after `get`
 * answered "none", or before `put` lands) until the second caller has got as far as it can, then lets the
 * first one go. No timing: the order is forced with deferreds on a single test dispatcher.
 */
class KeyStoreGetOrGenerateRaceTest {
    /** A storage that can hold the first `get` (after it answered) or the first `put` (before it lands). */
    private class GatedStorage(
        private val inner: KeyStorage = InMemoryKeyStorage(),
    ) : KeyStorage {
        var holdGet: CompletableDeferred<Unit>? = null
        var holdPut: CompletableDeferred<Unit>? = null
        val held = CompletableDeferred<Unit>()
        var failNextPut = false

        override suspend fun get(alias: String): ReadBuffer? {
            val answer = inner.get(alias)
            holdGet?.let {
                holdGet = null
                held.complete(Unit)
                it.await()
            }
            return answer
        }

        override suspend fun put(
            alias: String,
            pkcs8: ReadBuffer,
        ) {
            holdPut?.let {
                holdPut = null
                held.complete(Unit)
                it.await()
            }
            if (failNextPut) {
                failNextPut = false
                throw KeyStoreException.StorageFailure(retryable = true)
            }
            inner.put(alias, pkcs8)
        }

        override suspend fun delete(alias: String) = inner.delete(alias)

        override suspend fun aliases() = inner.aliases()
    }

    /** One key kind: how to get-or-generate it, load it, and name it by something comparable. */
    private class Kind(
        val name: String,
        val getOrGenerate: suspend (KeyStore) -> Any,
        val load: suspend (KeyStore) -> Any?,
        /** True when [key] is the key [stored] (same public key, or opens what the other sealed). */
        val same: suspend (key: Any, stored: Any) -> Boolean,
    )

    private fun signingKeyHex(key: Any): String = hex((key as SigningKey).verifyKey.exportEncoded())

    private fun agreementKeyHex(key: Any): String = hex((key as KeyAgreementKeyPair).publicKey.encoded)

    private fun hex(buffer: ReadBuffer): String =
        buffer.slice().toByteArray().joinToString("") {
            (it.toInt() and 0xFF).toString(16).padStart(2, '0')
        }

    private val kinds =
        listOf(
            Kind(
                "signing",
                { it.getOrGenerateSigning("a", SignatureScheme.EcdsaP256) },
                { it.loadSigning("a") },
                { k, s -> signingKeyHex(k) == signingKeyHex(s) },
            ),
            Kind(
                "aesGcm",
                { it.getOrGenerateAesGcm("a") },
                { it.loadAesGcm("a") },
                { k, s ->
                    val ops =
                        when (val w = CryptoCapabilities.aesGcm) {
                            is Aead.Blocking -> w.ops
                            is Aead.AsyncOnly -> w.ops
                        }
                    val sealed = ops.seal(k as AesGcmKey, hexBuffer("00112233445566778899aabbccddeeff"))
                    runCatching { ops.open(sealed, s as AesGcmKey) }.isSuccess
                },
            ),
            Kind(
                "keyAgreement",
                { it.getOrGenerateKeyAgreement("a", KeyAgreementCurve.P256) },
                { it.loadKeyAgreement("a") },
                { k, s -> agreementKeyHex(k) == agreementKeyHex(s) },
            ),
        )

    private fun forEachKind(
        arrange: GatedStorage.() -> Unit,
        body: suspend TestScope.(Kind, GatedStorage, KeyStore) -> Unit,
    ) {
        // Every kind runs, so a red run names all three that fail, not just the first.
        val failures = mutableListOf<String>()
        for (kind in kinds) {
            try {
                runTest {
                    val storage = GatedStorage().also(arrange)
                    body(kind, storage, SoftwareKeyStore(storage))
                }
            } catch (t: Throwable) {
                failures += "${kind.name}: ${t.message}"
            }
        }
        assertTrue(failures.isEmpty(), failures.joinToString("; "))
    }

    private suspend fun TestScope.bothCallersHoldTheStoredKey(
        kind: Kind,
        storage: GatedStorage,
        store: KeyStore,
        release: CompletableDeferred<Unit>,
    ) {
        val first = async(start = CoroutineStart.UNDISPATCHED) { kind.getOrGenerate(store) }
        storage.held.await() // the first caller is stopped inside the storage
        val second = async(start = CoroutineStart.UNDISPATCHED) { kind.getOrGenerate(store) }
        advanceUntilIdle() // the second caller goes as far as it can
        release.complete(Unit)
        val a = first.await()
        val b = second.await()
        val stored = assertNotNull(kind.load(store), "${kind.name}: nothing stored")
        assertTrue(kind.same(a, stored), "${kind.name}: the first caller holds a key that is not the stored one")
        assertTrue(kind.same(b, stored), "${kind.name}: the second caller holds a key that is not the stored one")
    }

    @Test
    fun twoCallersOfOneNewAliasShareTheKeyWhenTheFirstIsStoppedAfterGetAnsweredNone() {
        forEachKind({ holdGet = CompletableDeferred() }) { kind, storage, store ->
            bothCallersHoldTheStoredKey(kind, storage, store, checkNotNull(storage.holdGet))
        }
    }

    @Test
    fun twoCallersOfOneNewAliasShareTheKeyWhenTheFirstIsStoppedBeforePutLands() {
        forEachKind({ holdPut = CompletableDeferred() }) { kind, storage, store ->
            bothCallersHoldTheStoredKey(kind, storage, store, checkNotNull(storage.holdPut))
        }
    }

    @Test
    fun aCancelledFirstCallerLeavesNothingHalfWrittenAndDoesNotBlockTheAlias() {
        forEachKind({ holdPut = CompletableDeferred() }) { kind, storage, store ->
            val first = launch(start = CoroutineStart.UNDISPATCHED) { kind.getOrGenerate(store) }
            storage.held.await()
            val second = async(start = CoroutineStart.UNDISPATCHED) { kind.getOrGenerate(store) }
            advanceUntilIdle()
            first.cancelAndJoin()
            val key = second.await()
            val stored = assertNotNull(kind.load(store), "${kind.name}: nothing stored after the cancel")
            assertTrue(kind.same(key, stored), "${kind.name}: the surviving caller's key is not the stored one")
            // A later caller is let through and gets the same stored key.
            assertTrue(kind.same(kind.getOrGenerate(store), stored), "${kind.name}: a later caller")
        }
    }

    @Test
    fun aPersistThatThrowsLetsTheNextCallerThrough() {
        forEachKind({ failNextPut = true }) { kind, storage, store ->
            assertFailsWith<KeyStoreException.StorageFailure> { kind.getOrGenerate(store) }
            assertNull(kind.load(store), "${kind.name}: a failed persist must leave nothing stored")
            val key = kind.getOrGenerate(store)
            assertTrue(kind.same(key, assertNotNull(kind.load(store))), "${kind.name}: next caller")
        }
    }

    @Test
    fun deleteDuringGetOrGenerateWaitsForItAndThenRemovesTheNewKey() {
        forEachKind({ holdPut = CompletableDeferred() }) { kind, storage, store ->
            val gate = checkNotNull(storage.holdPut)
            val generating = async(start = CoroutineStart.UNDISPATCHED) { kind.getOrGenerate(store) }
            storage.held.await()
            val deleting = async(start = CoroutineStart.UNDISPATCHED) { store.delete("a") }
            advanceUntilIdle()
            assertFalse(deleting.isCompleted, "${kind.name}: delete must wait for the generate that is persisting")
            gate.complete(Unit)
            generating.await()
            assertTrue(deleting.await(), "${kind.name}: delete removes the key that was just persisted")
            assertNull(kind.load(store), "${kind.name}: alias is gone")
            assertEquals(emptySet(), store.aliases())
        }
    }
}
