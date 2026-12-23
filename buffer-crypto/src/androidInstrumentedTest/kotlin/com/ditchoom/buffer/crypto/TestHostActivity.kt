package com.ditchoom.buffer.crypto

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.fragment.app.FragmentActivity

/**
 * Bare host for instrumented tests that need a real [FragmentActivity] — the platform boundary
 * `userVerification(activity)` requires one (mirroring `BiometricPromptAuthenticator`). Declared in
 * this source set's `AndroidManifest.xml`; launched with `ActivityScenario`. No UI, no theme
 * requirements — `FragmentActivity` inflates against the default platform theme.
 *
 * It opens no other screen: a system screen on top of it would stay there and keep the next test's activity from coming up. What it was asked
 * to open is in [asked], and [opens] decides whether it "opened", as a device that has the screen or lacks it.
 */
class TestHostActivity : FragmentActivity() {
    val asked = mutableListOf<String?>()
    var opens: (Intent) -> Boolean = { true }

    override fun startActivity(intent: Intent) {
        asked += intent.action
        if (!opens(intent)) throw ActivityNotFoundException("no screen for ${intent.action}")
    }
}
