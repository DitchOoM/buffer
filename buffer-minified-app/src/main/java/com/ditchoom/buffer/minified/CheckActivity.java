package com.ditchoom.buffer.minified;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import com.ditchoom.buffer.ByteOrder;
import com.ditchoom.buffer.CachedFileRead;
import com.ditchoom.buffer.NativeMemoryAccessKt;
import java.io.File;
import java.io.FileInputStream;

/**
 * Calls each native function of the library once and says in the log, under MINIFIED, whether every one was found by its name. Java, so
 * that the app has no Kotlin of its own to configure; the library's Kotlin API is called by the names the compiler gives it.
 */
public class CheckActivity extends Activity {
    /** The native functions of the class, by the names they have in this app: the one way to tell a renamed one from an old kernel. */
    private static void namesAreKept() {
        // The name is made at run time: R8 follows a constant through a rename.
        String expected = new StringBuilder("tiaWoNdaerp").reverse().toString();
        for (java.lang.reflect.Method m : CachedFileRead.class.getDeclaredMethods()) {
            if (java.lang.reflect.Modifier.isNative(m.getModifiers()) && !m.getName().equals(expected)) {
                throw new IllegalStateException("the native function " + expected + " is called " + m.getName() + " in this app");
            }
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        String answer;
        try {
            namesAreKept();
            // JniDirectByteBufferAllocator.newDirectByteBuffer: wraps an address, which is not read.
            NativeMemoryAccessKt.wrapNativeAddress(com.ditchoom.buffer.BufferFactory.Companion, 4096L, 8, ByteOrder.BIG_ENDIAN);
            // A read asks nobody to load the library, so before load() it says that it is not there.
            long before = CachedFileRead.INSTANCE.read(-1, 0L, 8, 0L);
            if (before != CachedFileRead.NO_LIBRARY) throw new IllegalStateException("read before load() answered " + before);
            if (!CachedFileRead.INSTANCE.load()) throw new IllegalStateException("the library did not load");
            File file = new File(getFilesDir(), "minified");
            try (java.io.FileWriter w = new java.io.FileWriter(file)) {
                w.write("0123456789");
            }
            try (FileInputStream stream = new FileInputStream(file);
                    android.os.ParcelFileDescriptor fd = android.os.ParcelFileDescriptor.dup(stream.getFD())) {
                // CachedFileRead.preadNoWait: a function that is not found is told as "not supported" (-ENOSYS), which a kernel that
                // has no such call says too: namesAreKept tells the two apart there. Every other error is the kernel's own (address 0: no such memory), so the function was found.
                long got = CachedFileRead.INSTANCE.read(fd.getFd(), 0L, 8, 0L);
                if (got >= 0) throw new IllegalStateException("a read to address 0 answered " + got);
                // Every kernel that Android 12 runs on has the call.
                if (got == CachedFileRead.NOT_SUPPORTED && android.os.Build.VERSION.SDK_INT >= 31) {
                    throw new IllegalStateException("the native function was not found");
                }
            }
            answer = "OK";
        } catch (Throwable e) {
            answer = "FAILED " + e;
        }
        Log.i("MINIFIED", answer);
        finish();
    }
}
