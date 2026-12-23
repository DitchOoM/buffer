// JNI shim for wrapping a raw native address as a java.nio.DirectByteBuffer
// without going through Android's hidden-API-restricted reflective constructor
// `java.nio.DirectByteBuffer.<init>(long, int)`.
//
// env->NewDirectByteBuffer is a public JNI function that's been part of the
// spec since JNI 1.4 and is not subject to Android's non-SDK enforcement.

#include <errno.h>
#include <jni.h>
#include <sys/syscall.h>
#include <sys/uio.h>
#include <unistd.h>

#ifndef RWF_NOWAIT
#define RWF_NOWAIT 0x00000008
#endif

extern "C" JNIEXPORT jobject JNICALL
Java_com_ditchoom_buffer_JniDirectByteBufferAllocator_newDirectByteBuffer(
        JNIEnv *env,
        jclass /* cls */,
        jlong address,
        jint capacity) {
    return env->NewDirectByteBuffer(
            reinterpret_cast<void *>(static_cast<uintptr_t>(address)),
            static_cast<jlong>(capacity));
}

// The bytes of a file that are in memory, without waiting for the drive: how many were read, or -errno. 0 is not
// the end of the file: Linux 5.9 and 5.10 may answer it although the file goes on (readv(2), BUGS).
// Never -EINTR: nothing was read then, and the call is made again. The caller has checked that offset >= 0 and length > 0.
// By number, since libc has a function for it only from Android 13. The seccomp filter for apps, which would end the process at a call it does
// not know, lets this one through from Android 9, our oldest, on (bionic, SECCOMP_WHITELIST_COMMON.TXT); a kernel older than the call says ENOSYS.
//
// No allocation and no exception. Not @FastNative or @CriticalNative: a page of the destination may have to be brought in, and the copy
// itself takes as long as the read is large; the garbage collector would wait for such a call.
extern "C" JNIEXPORT jlong JNICALL
Java_com_ditchoom_buffer_CachedFileRead_preadNoWait(
        JNIEnv * /* env */,
        jclass /* cls */,
        jint descriptor,
        jlong address,
        jint length,
        jlong offset) {
    struct iovec into = {
            reinterpret_cast<void *>(static_cast<uintptr_t>(address)),
            static_cast<size_t>(length),
    };
    // The offset goes as two longs, the low half first; where a long has 64 bits the kernel takes it from the first alone.
    long got;
    do {
        got = syscall(__NR_preadv2, static_cast<long>(descriptor), &into, 1L, static_cast<long>(offset),
                      static_cast<long>(offset >> 32), static_cast<long>(RWF_NOWAIT));
    } while (got < 0 && errno == EINTR);
    return got < 0 ? -static_cast<jlong>(errno) : static_cast<jlong>(got);
}
