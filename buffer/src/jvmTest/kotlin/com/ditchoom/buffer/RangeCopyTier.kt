package com.ditchoom.buffer

/**
 * True when the range copies run the plain tier (JDK 8-20, Android, and `jvmTest`, where the multi-release classes trail the
 * main ones on the classpath): `ByteBufferRangeCopyKt` then comes from the main classes, not from the `java21` tier that has the
 * absolute bulk put.
 */
internal val PLAIN_RANGE_COPY: Boolean =
    Class
        .forName("com.ditchoom.buffer.ByteBufferRangeCopyKt")
        .protectionDomain.codeSource.location.path
        .let { !it.contains("java21") }
