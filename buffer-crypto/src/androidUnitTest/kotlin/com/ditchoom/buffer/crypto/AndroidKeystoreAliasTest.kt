package com.ditchoom.buffer.crypto

import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import java.io.InputStream
import java.io.OutputStream
import java.security.Key
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.KeyStoreSpi
import java.security.UnrecoverableKeyException
import java.security.cert.Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Collections
import java.util.Date
import java.util.Enumeration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import java.security.KeyStoreException as JcaKeyStoreException

/**
 * The provider's alias lookups over a `java.security.KeyStore` whose SPI behaves like the Android keystore's,
 * off-device: `containsAlias` answers `false` for a keystore error, and `getKey` throws instead.
 */
class AndroidKeystoreAliasTest {
    @Test
    fun twoRacingGetOrGeneratesEndWithOneKey() =
        runTest {
            val spi = FakeKeystoreSpi()
            val provider = providerOver(spi)
            val generations = AtomicInteger(0)

            val racers =
                (1..2).map { racer ->
                    async {
                        provider.getOrGenerateEntry(
                            ALIAS,
                            ProtectedKeyAlgorithm.AesGcm,
                            reattach = { spi.entries[ALIAS] as SecretKeySpec? },
                            generate = {
                                generations.incrementAndGet()
                                SecretKeySpec(ByteArray(KEY_BYTES) { racer.toByte() }, "AES").also {
                                    spi.entries[ALIAS] = it
                                }
                            },
                        )
                    }
                }
            val keys = racers.awaitAll().map { entry -> keyOf(entry) }

            assertEquals(1, generations.get(), "the second caller must see the first caller's key, not make another")
            assertEquals(keys[0], keys[1], "both callers hold the one stored key")
            assertEquals(keys[0], spi.entries[ALIAS])
        }

    @Test
    fun containsOnAKeystoreThatCannotAnswerIsAStorageFailureNotFalse() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.failing = true
            val provider = providerOver(spi)

            val failure = assertFailsWith<KeyStoreException.StorageFailure> { provider.containsAlias(ALIAS) }
            assertTrue(failure.retryable)
        }

    @Test
    fun deleteOnAKeystoreThatCannotAnswerIsAStorageFailureNotFalse() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.failing = true
            val provider = providerOver(spi)

            assertFailsWith<KeyStoreException.StorageFailure> { provider.deleteAlias(ALIAS) }
            assertTrue(spi.entries.containsKey(ALIAS), "a delete that cannot tell whether the key is there leaves it")
        }

    @Test
    fun deleteRemovesAKeyThatContainsAliasCannotSee() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.containsAliasBlind = true
            val provider = providerOver(spi)

            assertTrue(provider.containsAlias(ALIAS))
            assertTrue(provider.deleteAlias(ALIAS), "the key was there and was removed")
            assertTrue(!spi.entries.containsKey(ALIAS))
            assertEquals(false, provider.deleteAlias(ALIAS), "nothing left to remove")
        }

    @Test
    fun aLoadOnAKeystoreThatCannotAnswerIsAStorageFailureNotAbsent() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.failing = true
            val provider = providerOver(spi)

            val failure =
                assertFailsWith<KeyStoreException.StorageFailure>("a stored key is never reported absent") {
                    provider.reattachAesGcm(ALIAS, ProtectedKeySpec())
                }
            assertTrue(failure.retryable)
        }

    @Test
    fun aLoadWhoseEntryReadMissesAKeyTheLookupFoundIsAStorageFailure() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            // The platform's getEntry answers null when its metadata read fails, while getKey still finds the key.
            spi.containsAliasBlind = true
            val provider = providerOver(spi)

            assertFailsWith<KeyStoreException.StorageFailure> { provider.reattachAesGcm(ALIAS, ProtectedKeySpec()) }
        }

    @Test
    fun aStoreReadThatFailsIsAStoreFailureNotAHardwareKeyFailure() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            val provider = providerOver(spi)

            // The entry is there, and reading its KeyInfo fails: a host JVM has no AndroidKeyStore provider, which the
            // next call would only find again.
            val failure =
                assertFailsWith<KeyStoreException.StorageFailure> { provider.reattachAesGcm(ALIAS, ProtectedKeySpec()) }
            assertTrue(!failure.retryable)
        }

    /** A refused key is deleted even when `containsAlias` answers `false` for a keystore that could not answer. */
    @Test
    fun aRefusedKeyThatContainsAliasCannotSeeIsStillDeleted() {
        val spi = FakeKeystoreSpi()
        spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
        spi.containsAliasBlind = true
        DiscardedKeys(keyStoreOver(spi)).discard(ALIAS, outsideHardware)
        assertTrue(!spi.entries.containsKey(ALIAS))
    }

    /** While the keystore will not delete a refused key, a lookup repeats the refusal; it never reattaches the key. */
    @Test
    fun aRefusedKeyThatCouldNotBeDeletedNeverComesBackAsAStoredKey() {
        val spi = FakeKeystoreSpi()
        spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
        spi.failing = true
        val discarded = DiscardedKeys(keyStoreOver(spi))
        discarded.discard(ALIAS, outsideHardware)

        val refusal = assertFailsWith<InsufficientKeyCustody> { discarded.clearOrRefuse(ALIAS) }
        assertEquals(OfferedCustody.Unreported, refusal.offered)
        assertTrue(spi.entries.containsKey(ALIAS))

        spi.failing = false
        discarded.clearOrRefuse(ALIAS)
        assertTrue(!spi.entries.containsKey(ALIAS), "the lookup that finds the keystore answering deletes it first")

        spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
        discarded.clearOrRefuse(ALIAS)
        assertTrue(spi.entries.containsKey(ALIAS), "a key made afterwards is not the refused one")
    }

    /**
     * The provider's own reads honour the refusal: a refused key the keystore will not delete is not loaded, not
     * generated over, not reported present, and not listed, and the first read that can deletes it.
     */
    @Test
    fun everyReadOfARefusedKeyRepeatsTheRefusalUntilItIsGone() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.entries[OTHER_ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.undeletable = true
            val discarded = DiscardedKeys(keyStoreOver(spi)).apply { discard(ALIAS, outsideHardware) }
            val provider = providerOver(spi, discarded)

            assertFailsWith<InsufficientKeyCustody> { provider.reattachAesGcm(ALIAS, ProtectedKeySpec()) }
            assertFailsWith<InsufficientKeyCustody> {
                provider.getOrGenerateEntry(
                    ALIAS,
                    ProtectedKeyAlgorithm.AesGcm,
                    reattach = { error("never reattached") },
                    generate = { error("never generated over") },
                )
            }
            assertFailsWith<InsufficientKeyCustody> { provider.containsAlias(ALIAS) }
            assertEquals(setOf(OTHER_ALIAS), provider.listAliases(STORE))
            assertTrue(spi.entries.containsKey(ALIAS))

            spi.undeletable = false
            assertEquals(false, provider.containsAlias(ALIAS), "the read that can delete it does")
            assertEquals(setOf(OTHER_ALIAS), spi.entries.keys.toSet())
        }

    /** A delete the keystore answers with "no such key" while it is there, as API 28–30 can, keeps the refusal. */
    @Test
    fun aDeleteThatMissesARefusedKeyKeepsItRefused() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.undeletable = true
            val discarded = DiscardedKeys(keyStoreOver(spi)).apply { discard(ALIAS, outsideHardware) }
            val provider = providerOver(spi, discarded)

            spi.reportsAbsent = true
            assertEquals(false, provider.deleteAlias(ALIAS))
            spi.reportsAbsent = false

            assertFailsWith<InsufficientKeyCustody> { provider.reattachAesGcm(ALIAS, ProtectedKeySpec()) }
        }

    /** A key made for a caller cancelled meanwhile is deleted from the keystore: nobody holds it to close it. */
    @Test
    fun anEphemeralKeyItsCallerWasCancelledOutOfIsDeleted() =
        runTest {
            val spi = FakeKeystoreSpi()
            val provider = providerOver(spi)
            lateinit var caller: Job
            caller =
                launch {
                    provider.ephemeralOp(ALIAS) {
                        spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
                        caller.cancel()
                    }
                }
            caller.join()
            assertTrue(caller.isCancelled)
            assertTrue(!spi.entries.containsKey(ALIAS), "the key nobody received is deleted")
        }

    /** A tier assertion on the bare provider reports the probe that could not answer, not an ineligible algorithm. */
    @Test
    fun aTierAssertionOnTheProviderSurfacesAnUnansweredProbe() =
        runTest {
            val busy = agreementRefusal(listOf(KeystoreFailureFact.Unclassifiable))
            val provider = providerOver(FakeKeystoreSpi(), probed = busy)
            assertTrue(!provider.eligible(ProtectedKeyAlgorithm.EcdhP256))
            assertFailsWith<HardwareKeyException.TransientHardwareFailure> {
                provider.requireTier(ProtectedKeyAlgorithm.EcdhP256, CustodyTier.Hardware)
            }
            assertFailsWith<HardwareKeyException.AlgorithmNotEligible> {
                provider.requireTier(ProtectedKeyAlgorithm.Ed25519, CustodyTier.Hardware)
            }
            provider.requireTier(ProtectedKeyAlgorithm.EcdsaP256, CustodyTier.Hardware)
        }

    @Test
    fun aPrivateKeyThatIsNotP256IsAKeyOfAnotherTypeNotASigningKey() =
        runTest {
            listOf(softwarePrivateKey("RSA", null), softwarePrivateKey("EC", "secp384r1")).forEach { other ->
                val spi = FakeKeystoreSpi()
                spi.entries[ALIAS] = other
                val provider = providerOver(spi)

                assertFailsWith<KeyStoreException.CorruptEntry>("${other.algorithm} is not a key this store writes") {
                    provider.getOrGenerateEntry(
                        ALIAS,
                        ProtectedKeyAlgorithm.EcdsaP256,
                        reattach = { error("never reattached") },
                        generate = { error("never generated over") },
                    )
                }
                assertNull(provider.reattachSigning(ALIAS, ProtectedKeySpec()), "a load of another kind is absent")
            }
        }

    /** An entry the keystore holds and cannot build a key from is a corrupt entry: there, never generated over. */
    @Test
    fun anEntryTheKeystoreCannotBuildIsCorruptAndThere() =
        runTest {
            val spi = FakeKeystoreSpi()
            spi.entries[ALIAS] = SecretKeySpec(ByteArray(KEY_BYTES), "AES")
            spi.unbuildable = true
            val provider = providerOver(spi)

            assertTrue(provider.containsAlias(ALIAS))
            assertFailsWith<KeyStoreException.CorruptEntry> { provider.reattachAesGcm(ALIAS, ProtectedKeySpec()) }
            assertFailsWith<KeyStoreException.CorruptEntry> {
                provider.getOrGenerateEntry(
                    ALIAS,
                    ProtectedKeyAlgorithm.AesGcm,
                    reattach = { error("never reattached") },
                    generate = { error("never generated over") },
                )
            }
        }

    private fun softwarePrivateKey(
        algorithm: String,
        curve: String?,
    ): java.security.PrivateKey =
        KeyPairGenerator
            .getInstance(algorithm)
            .apply { if (curve != null) initialize(ECGenParameterSpec(curve)) else initialize(RSA_BITS) }
            .generateKeyPair()
            .private

    // A dispatcher of its own, so each keystore section suspends the caller and the two racers interleave.
    private fun TestScope.providerOver(
        spi: FakeKeystoreSpi,
        discarded: DiscardedKeys = DiscardedKeys(keyStoreOver(spi)),
        probed: Settlement<AgreementSupport> = Settlement.Settled(AgreementSupport.NotSupported),
    ) = AndroidKeystoreHardwareKeyProvider(
        keyStoreOver(spi),
        StandardTestDispatcher(testScheduler),
        discarded,
        probeAgreement = { probed },
    )

    private fun keyStoreOver(spi: FakeKeystoreSpi): KeyStore {
        val keyStore = object : KeyStore(spi, null, "fake") {}
        keyStore.load(null)
        return keyStore
    }

    private val outsideHardware = Undeleted.OutsideHardware(ProtectedKeyAlgorithm.AesGcm, OfferedCustody.Unreported)

    private fun keyOf(entry: AliasEntry<SecretKeySpec>): SecretKeySpec =
        when (entry) {
            is AliasEntry.Attached -> entry.key
            is AliasEntry.Generated -> entry.key
            is AliasEntry.HoldsOther -> error("unexpected ${entry.stored}")
        }

    /** An in-memory keystore SPI with the Android keystore's two lookup behaviours. */
    private class FakeKeystoreSpi : KeyStoreSpi() {
        val entries = ConcurrentHashMap<String, Key>()

        /**
         * The keystore cannot answer: `getKey` throws what a device throws, an `UnrecoverableKeyException` caused by an
         * `android.security.KeyStoreException`, and `containsAlias` answers `false`.
         */
        @Volatile var failing = false

        /** The keystore answers lookups and refuses every delete. */
        @Volatile var undeletable = false

        /** `getKey` answers `null` for a stored key, as API 28–30 can when the keystore could not answer. */
        @Volatile var reportsAbsent = false

        /** The entry is there and cannot be turned into a key: `UnrecoverableKeyException` with no keystore cause. */
        @Volatile var unbuildable = false

        /** `containsAlias` and `isKeyEntry` answer `false` whatever is stored, as the platform's do on a failure. */
        @Volatile var containsAliasBlind = false

        override fun engineGetKey(
            alias: String,
            password: CharArray?,
        ): Key? {
            if (failing) throw UnrecoverableKeyException("unavailable").apply { initCause(androidKeystoreFailure()) }
            if (unbuildable && entries.containsKey(alias)) throw UnrecoverableKeyException("no certificate")
            return if (reportsAbsent) null else entries[alias]
        }

        /** The platform reads an entry without a password, and answers `null` for one its metadata read misses. */
        override fun engineGetEntry(
            alias: String,
            protParam: KeyStore.ProtectionParameter?,
        ): KeyStore.Entry? =
            when (val key = if (engineContainsAlias(alias)) engineGetKey(alias, null) else null) {
                is SecretKey -> KeyStore.SecretKeyEntry(key)
                else -> null
            }

        override fun engineContainsAlias(alias: String): Boolean =
            when {
                failing || containsAliasBlind -> false
                else -> entries.containsKey(alias)
            }

        override fun engineDeleteEntry(alias: String) {
            if (failing || undeletable) throw JcaKeyStoreException("keystore unavailable")
            entries.remove(alias)
        }

        override fun engineAliases(): Enumeration<String> = Collections.enumeration(entries.keys.toList())

        override fun engineSize(): Int = entries.size

        override fun engineIsKeyEntry(alias: String): Boolean = engineContainsAlias(alias)

        override fun engineIsCertificateEntry(alias: String): Boolean = false

        override fun engineGetCertificateChain(alias: String): Array<Certificate>? = null

        override fun engineGetCertificate(alias: String): Certificate? = null

        override fun engineGetCreationDate(alias: String): Date? = null

        override fun engineSetKeyEntry(
            alias: String,
            key: Key,
            password: CharArray?,
            chain: Array<out Certificate>?,
        ) = throw UnsupportedOperationException()

        override fun engineSetKeyEntry(
            alias: String,
            key: ByteArray,
            chain: Array<out Certificate>?,
        ) = throw UnsupportedOperationException()

        override fun engineSetCertificateEntry(
            alias: String,
            cert: Certificate,
        ) = throw UnsupportedOperationException()

        override fun engineGetCertificateAlias(cert: Certificate): String? = null

        override fun engineStore(
            stream: OutputStream?,
            password: CharArray?,
        ) = Unit

        override fun engineLoad(
            stream: InputStream?,
            password: CharArray?,
        ) = Unit
    }

    private companion object {
        /**
         * An `android.security.KeyStoreException`, the cause a device's `getKey` failure carries. The host's
         * android.jar stubs throw from every constructor, so the instance is allocated without one; only its type is
         * read.
         */
        fun androidKeystoreFailure(): Throwable {
            val unsafeField = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
            unsafeField.isAccessible = true
            val unsafe = unsafeField.get(null)
            val allocate = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            return allocate.invoke(unsafe, android.security.KeyStoreException::class.java) as Throwable
        }

        const val STORE = "store:"
        const val ALIAS = "store:identity"
        const val OTHER_ALIAS = "store:other"
        const val KEY_BYTES = 16
        const val RSA_BITS = 1024
    }
}
