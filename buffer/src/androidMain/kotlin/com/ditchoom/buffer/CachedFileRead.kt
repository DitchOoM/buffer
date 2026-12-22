package com.ditchoom.buffer

/**
 * Reads what the system holds of a file in memory, without waiting for the drive (`preadv2` with `RWF_NOWAIT`), for `com.ditchoom:file`.
 *
 * It is here because this module's library is in every app that uses buffers already. Not for apps: it takes a raw descriptor and a raw
 * address and checks neither.
 */
@InternalBufferApi
object CachedFileRead {
    /** The answer where the kernel has no such call, or this module's library could not be loaded (a unit test on a host JVM). */
    const val NOT_SUPPORTED: Long = -38 // -ENOSYS

    private fun interface Call {
        fun read(
            descriptor: Int,
            address: Long,
            length: Int,
            offset: Long,
        ): Long
    }

    private val call: Call =
        try {
            System.loadLibrary("ditchoom_buffer_jni")
            Call(::preadNoWait)
        } catch (_: UnsatisfiedLinkError) {
            Call { _, _, _, _ -> NOT_SUPPORTED }
        }

    /**
     * Reads up to [length] bytes at [offset] of the open file [descriptor] to [address]: how many came, which may be fewer than are in the
     * file, 0 at its end, or the negative `errno`. `-EAGAIN` says the next byte is not in memory; [NOT_SUPPORTED], `-EOPNOTSUPP` and
     * `-EINVAL` that this system or this file's volume has no such read.
     *
     * The caller keeps [descriptor] open, and [length] bytes at [address] its own, until this returns.
     */
    fun read(
        descriptor: Int,
        address: Long,
        length: Int,
        offset: Long,
    ): Long = call.read(descriptor, address, length, offset)

    // Bound by its name, so a change here that buffer_jni.cpp does not follow is not seen by either compiler: CachedFileReadTest checks each argument.
    @JvmStatic
    private external fun preadNoWait(
        descriptor: Int,
        address: Long,
        length: Int,
        offset: Long,
    ): Long
}
