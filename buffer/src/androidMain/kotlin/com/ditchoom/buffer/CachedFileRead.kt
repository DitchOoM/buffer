package com.ditchoom.buffer

/**
 * Reads what the system holds of a file in memory, without waiting for the drive (`preadv2` with `RWF_NOWAIT`), for `com.ditchoom:file`.
 *
 * It is here because this module's library is in every app that uses buffers already. Not for apps: it takes a raw descriptor and a raw
 * address and cannot check either.
 *
 * [load] finds the library, which reads the disk (StrictMode counts it), so it is called off the main thread, where a file is opened. [read]
 * never loads: before a successful [load] it answers [NO_LIBRARY].
 */
@InternalBufferApi
object CachedFileRead {
    /** The answer where the kernel has no such call, or a library without the function (an unit test on a host JVM): `-ENOSYS`. */
    const val NOT_SUPPORTED: Long = -38

    /** The answer when this module's library was not loaded ([load] was not called, or failed). No `errno` is as large. */
    const val NO_LIBRARY: Long = -1_000_000

    /**
     * The answer 0: nothing came, and nothing is told, so ask with a normal read. **Never take it for the end of the file**: Linux 5.9 and
     * 5.10 may answer 0 although the file goes on (`readv(2)`, BUGS). At the end of the file the answer is this or `-EAGAIN`.
     */
    const val NOTHING_TOLD: Long = 0

    private const val UNLOADED = 0
    private const val LOADED = 1
    private const val FAILED = 2

    @Volatile
    private var state = UNLOADED

    /**
     * Loads this module's library if that has not happened: whether it is there. A library that failed to load is not tried again. It may read
     * the disk, so not on a thread that must not.
     */
    fun load(): Boolean {
        when (state) {
            LOADED -> return true
            FAILED -> return false
        }
        // Two threads may both load: the system takes the second call as the first.
        val loaded =
            try {
                System.loadLibrary("ditchoom_buffer_jni")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            }
        state = if (loaded) LOADED else FAILED
        return loaded
    }

    /**
     * Reads up to [length] bytes at [offset] of the open file [descriptor] to [address]: how many came, or [NOTHING_TOLD], or the negative
     * `errno`.
     *
     * Fewer bytes than asked say nothing about the end of the file: the rest may only not be in memory. `-EAGAIN` says that the next byte is
     * not in memory. [NOT_SUPPORTED], `-EOPNOTSUPP` and `-EINVAL` say that this system or this file's volume has no such read, [NO_LIBRARY]
     * that [load] did not find the library. A signal that ends the call early is not an answer: the call is made again.
     *
     * A negative [offset] is refused here, since the system reads at the file's own position for -1. A [length] of 0 is refused too: its
     * answer would be [NOTHING_TOLD], whatever the file holds.
     *
     * The caller keeps [descriptor] open, and [length] bytes at [address] its own, until this returns.
     * @throws IllegalArgumentException when [offset] is negative, or [length] is not positive.
     */
    fun read(
        descriptor: Int,
        address: Long,
        length: Int,
        offset: Long,
    ): Long {
        require(offset >= 0) { "offset $offset is negative" }
        require(length > 0) { "length $length is not positive" }
        if (state != LOADED) return NO_LIBRARY
        return try {
            preadNoWait(descriptor, address, length, offset)
        } catch (_: UnsatisfiedLinkError) {
            // A library without the function: one an app took the function out of, or an older one.
            NOT_SUPPORTED
        }
    }

    // Bound by its name, so a change here that buffer_jni.cpp does not follow is not seen by either compiler: CachedFileReadTest checks each argument.
    @JvmStatic
    private external fun preadNoWait(
        descriptor: Int,
        address: Long,
        length: Int,
        offset: Long,
    ): Long
}
