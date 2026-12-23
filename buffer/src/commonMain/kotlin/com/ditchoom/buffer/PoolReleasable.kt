package com.ditchoom.buffer

/**
 * Marker interface for objects that hold a reference to a pooled buffer.
 * Calling [releaseToPool] decrements the parent's reference count.
 */
interface PoolReleasable {
    /**
     * Gives the reference back, once; calling it again does nothing. Every later use of this object throws
     * [IllegalStateException], on this thread and on any that learned of the call; a use that races it on another thread is
     * a bug in the caller (see [PlatformBuffer.freeNativeMemory]).
     */
    fun releaseToPool()
}
