# Consumer R8/ProGuard rules for com.ditchoom:buffer, applied to every Android app that shrinks with this library
# (packaged into the AAR as proguard.txt).
#
# libditchoom_buffer_jni.so binds its functions by the names of their classes (JniDirectByteBufferAllocator, CachedFileRead). An app that
# does not use AGP's proguard-android-optimize.txt, which keeps native methods, would have R8 rename the class, and the first call would
# fail with UnsatisfiedLinkError. scripts/AarJniRulesCheck.java fails the build of any AAR with a native library and no such rule.
-keepclasseswithmembernames,includedescriptorclasses class com.ditchoom.buffer.** {
    native <methods>;
}
