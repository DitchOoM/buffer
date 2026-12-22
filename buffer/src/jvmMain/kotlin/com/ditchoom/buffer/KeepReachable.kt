package com.ditchoom.buffer

/**
 * JDK 8, which has no `Reference.reachabilityFence`: entering the monitor is the use of [owner] that its documentation names as the
 * replacement. Nobody else locks a buffer, so it never waits. JDK 11+ loads the version of `jvm11Main` instead.
 */
@PublishedApi
internal actual fun keepReachable(owner: Any) {
    synchronized(owner) {}
}
