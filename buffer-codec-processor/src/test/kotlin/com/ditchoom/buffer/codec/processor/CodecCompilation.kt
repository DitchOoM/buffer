package com.ditchoom.buffer.codec.processor

import com.tschuchort.compiletesting.KotlinCompilation

/** A compilation for what a user of the codecs builds: Java 17, as buffer's inline functions are Java 17 bytecode on the JVM. */
internal fun codecCompilation(): KotlinCompilation = KotlinCompilation().apply { jvmTarget = "17" }
