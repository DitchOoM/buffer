package com.ditchoom.buffer.crypto

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Runs the REAL Android probe ([AndroidUserVerification]) on whatever device or emulator is
 * attached — the common contract suite only exercises fakes, so this is the only place the
 * `canAuthenticate` mapping, the `KeyguardManager` read, and the remedies execute against
 * an actual OS. The assertions are device-state-agnostic: they hold on an enrolled Pixel, a
 * lock-screen-less emulator, and an OEM build alike, because they check *internal consistency* and
 * *platform-impossibility* rather than any particular state.
 */
@RunWith(AndroidJUnit4::class)
class UserVerificationInstrumentedTest {
    private fun <T> withVerification(block: (FragmentActivity, UserVerification) -> T): T {
        ActivityScenario.launch(TestHostActivity::class.java).use { scenario ->
            var result: T? = null
            scenario.onActivity { activity ->
                result = block(activity, userVerification(activity))
            }
            @Suppress("UNCHECKED_CAST")
            return result as T
        }
    }

    /** Android always has a verification facility: the probe must report [Supported], never throw. */
    @Test
    fun probeReportsSupported() {
        val availability = withVerification { _, v -> v.availability() }
        assertTrue(availability is UserVerificationAvailability.Supported, "Android is never Unsupported")
        // The state itself is device-dependent; log it so a per-device run reports what this
        // OS/OEM/enrollment combination actually produced.
        Log.i("UserVerificationTest", "probe -> ${availability.biometric} / ${availability.deviceCredential}")
    }

    /**
     * The probe must never report a state Android cannot produce: the Apple-only variants, or the
     * two lockout states `canAuthenticate` is blind to (they surface post-prompt only, and this
     * release wires no post-prompt mapping).
     */
    @Test
    fun probeNeverReportsAndroidImpossibleStates() {
        val supported = withVerification { _, v -> v.availability() } as UserVerificationAvailability.Supported
        val impossible =
            when (supported.biometric) {
                is BiometricAvailability.Actionable.PermissionDenied,
                BiometricAvailability.Actionable.SensorDisconnected,
                BiometricAvailability.Actionable.SensorNotPaired,
                is BiometricAvailability.Actionable.LockedOutUntilCredential,
                BiometricAvailability.Actionable.LockedOutTemporarily,
                -> true
                else -> false
            }
        assertTrue(!impossible, "Android probe reported an Android-impossible state: ${supported.biometric}")
    }

    /** The credential field and the OS keyguard must agree — they are reads of the same fact. */
    @Test
    fun deviceCredentialAgreesWithKeyguard() {
        val (supported, secure) =
            withVerification { activity, v ->
                val keyguard = activity.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
                (v.availability() as UserVerificationAvailability.Supported) to keyguard.isDeviceSecure
            }
        val expected =
            if (secure) DeviceCredentialAvailability.Available else DeviceCredentialAvailability.NotSet
        assertEquals(expected, supported.deviceCredential)
    }

    /**
     * Two probes of an unchanged device compare EQUAL — the value-equality contract
     * `distinctUntilChanged`-style consumers rely on. This exercises the real impls' overridden
     * `equals` (the action-carrying states are classes, not data objects).
     */
    @Test
    fun reProbeOfUnchangedDeviceComparesEqual() {
        val (first, second) = withVerification { _, v -> v.availability() to v.availability() }
        assertEquals(first, second)
    }

    /**
     * What a remedy of [state] answers and which screens it asked for, on an activity that [opens] them or has none. The remedy is run on
     * every device, whatever its lock and its sensors are; that a real device has the screens is not what this shows.
     */
    private fun remedy(
        state: (FragmentActivity) -> (suspend () -> Boolean)?,
        opens: (Intent) -> Boolean,
    ): Pair<Boolean, List<String?>> =
        ActivityScenario.launch(TestHostActivity::class.java).use { scenario ->
            lateinit var host: TestHostActivity
            scenario.onActivity {
                it.opens = opens
                host = it
            }
            val launched = runBlocking { assertNotNull(state(host), "Android always publishes a route")() }
            launched to host.asked.toList()
        }

    private val enrollment: (FragmentActivity) -> (suspend () -> Boolean)? = { AndroidNotEnrolled(it).openEnrollment }
    private val lockSetup: (FragmentActivity) -> (suspend () -> Boolean)? = { AndroidDeviceLockNotSet(it).openDeviceLockSetup }

    /** The enrollment remedy asks for the enrollment screen of this API level, and says whether it opened. */
    @Test
    fun theEnrollmentRemedySaysWhetherTheScreenOpened() {
        @Suppress("DEPRECATION") // the only enrollment screen of API 28 and 29
        val screen = if (enrollsBiometrics) Settings.ACTION_BIOMETRIC_ENROLL else Settings.ACTION_FINGERPRINT_ENROLL
        assertEquals(true to listOf<String?>(screen), remedy(enrollment) { true })
        assertEquals(false to listOf<String?>(screen), remedy(enrollment) { false })
    }

    /** The lock-setup remedy falls back to the security settings where the enrollment screen is missing, and says so when both are. */
    @Test
    fun theLockSetupRemedyFallsBackAndSaysWhetherAScreenOpened() {
        val security = Settings.ACTION_SECURITY_SETTINGS
        val all = if (enrollsBiometrics) listOf(Settings.ACTION_BIOMETRIC_ENROLL, security) else listOf(security)
        assertEquals(true to all.take(1), remedy(lockSetup) { true })
        assertEquals(true to all, remedy(lockSetup) { it.action == security })
        assertEquals(false to all, remedy(lockSetup) { false })
    }

    private val enrollsBiometrics get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R
}
