package com.ditchoom.buffer.pool

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import androidx.startup.Initializer
import com.ditchoom.buffer.ByteCount
import com.ditchoom.buffer.MiB

/**
 * Trims [BufferPool.io] on Android memory signals, with no wiring in the app.
 *
 * Merged into the app's single `androidx.startup.InitializationProvider`. It registers [ComponentCallbacks2] on the
 * application context and allocates no slab: the callbacks reach the pool only if something has already made it.
 *
 * Opt out with `tools:node="remove"` on this initializer's `<meta-data>` in the app manifest, then call
 * `BufferPool.io.trim()` from the app's own callback:
 *
 * ```xml
 * <provider android:name="androidx.startup.InitializationProvider"
 *           android:authorities="${applicationId}.androidx-startup" tools:node="merge">
 *     <meta-data android:name="com.ditchoom.buffer.pool.IoPoolTrimInitializer" tools:node="remove" />
 * </provider>
 * ```
 */
class IoPoolTrimInitializer : Initializer<Unit> {
    override fun create(context: Context) {
        context.applicationContext.registerComponentCallbacks(IoPoolTrimCallbacks)
    }

    override fun dependencies(): List<Class<out Initializer<*>>> = emptyList()
}

internal object IoPoolTrimCallbacks : ComponentCallbacks2 {
    /** What each level keeps idle: 1 MiB while the app is hidden or the device is short, nothing once it is a background process. */
    internal fun keepFor(level: Int): ByteCount? =
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> ByteCount.ZERO
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> 1.MiB
            else -> null
        }

    override fun onTrimMemory(level: Int) {
        val keep = keepFor(level) ?: return
        IoBufferPool.existing()?.trim(keep)
    }

    override fun onLowMemory() {
        IoBufferPool.existing()?.trim()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit
}
