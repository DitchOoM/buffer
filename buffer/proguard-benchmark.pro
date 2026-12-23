# ProGuard/R8 rules for AndroidX Benchmark
# Keep library classes while allowing R8 to optimize method bodies

# Keep all buffer library classes but allow R8 to optimize bytecode within methods
# - Prevents class/method removal (needed for benchmarks to call them)
# - Allows inlining, dead code elimination, and other optimizations within methods
-keep,allowoptimization class com.ditchoom.buffer.** { *; }

# What can be overridden stays overridable. R8 sees :buffer alone here and, with -allowaccessmodification, makes every class and method
# final that nothing in :buffer extends or overrides. The test APK then adds modules that do (:buffer-pool's PooledBuffer overrides
# CheckedBuffer.generation), and such a class does not load. checkBenchmarkTestClassesLink fails when that happens again.
# Final, private and static methods are optimized as before.
-keep !final class com.ditchoom.buffer.** { !final !private !static <methods>; }

# Keep benchmark class and test method names for readable reports
-keepnames class com.ditchoom.buffer.AndroidBufferBenchmark
-keepclassmembernames class com.ditchoom.buffer.AndroidBufferBenchmark {
    @org.junit.Test <methods>;
}
