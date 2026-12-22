@file:Suppress("unused") // Loaded at runtime via multi-release JAR, not referenced directly

package com.ditchoom.buffer

import java.lang.ref.Reference

/** JDK 11+: the JDK's own fence, which costs nothing. */
internal fun keepReachable(owner: Any) = Reference.reachabilityFence(owner)
