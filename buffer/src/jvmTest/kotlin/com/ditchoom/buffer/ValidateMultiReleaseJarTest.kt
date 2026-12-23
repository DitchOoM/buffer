package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Validates multi-release JAR functionality.
 *
 * For manual validation with different JVM versions, run:
 *   ./gradlew :buffer:jvmJar
 *   /path/to/java11/bin/java -cp buffer/build/libs/buffer-jvm-*.jar \
 *       -jar buffer/build/libs/buffer-jvm-*.jar
 */
class ValidateMultiReleaseJarTest {
    /** The oldest Java this jar runs on, in the class file itself: major version 61 is Java 17. */
    @Test
    fun `the base classes are Java 17 classes`() {
        val file = checkNotNull(javaClass.getResourceAsStream("/com/ditchoom/buffer/BaseJvmBuffer.class"))
        val header = file.use { it.readNBytes(8) }
        assertEquals(61, header[7].toInt())
    }

    @Test
    fun `DirectBufferAddressHelper loads correct implementation`() {
        val javaVersion = System.getProperty("java.specification.version")
        val majorVersion = javaVersion?.substringBefore('.')?.toIntOrNull() ?: 8

        val addressHelperClass = Class.forName("com.ditchoom.buffer.DirectBufferAddressHelperKt")
        val resourceName = addressHelperClass.name.replace('.', '/') + ".class"
        val classUrl = addressHelperClass.classLoader?.getResource(resourceName)
        val urlStr = classUrl?.toString() ?: ""

        // Verify class loads successfully
        assertTrue(urlStr.isNotEmpty(), "DirectBufferAddressHelperKt class should be loadable")

        // On Java 21+, should use META-INF/versions/21 if running from JAR
        if (urlStr.contains(".jar!")) {
            if (majorVersion >= 21) {
                assertTrue(
                    urlStr.contains("META-INF/versions/21"),
                    "On Java $majorVersion, should load from META-INF/versions/21",
                )
            }
        }
    }

    @Test
    fun `BufferMismatchHelper finds mismatch correctly`() {
        val buffer1 = java.nio.ByteBuffer.allocate(1000)
        val buffer2 = java.nio.ByteBuffer.allocate(1000)
        repeat(1000) {
            buffer1.put(it.toByte())
            buffer2.put(it.toByte())
        }
        buffer1.flip()
        buffer2.flip()

        // Modify one byte
        buffer2.put(500, 99.toByte())

        val result = BufferMismatchHelper.mismatch(buffer1, buffer2)

        assertEquals(500, result, "Mismatch should be at position 500")
    }

    @Test
    fun `DirectBufferAddressHelper returns valid address`() {
        val directBuffer = java.nio.ByteBuffer.allocateDirect(64)
        val address = getDirectBufferAddress(directBuffer)

        assertNotEquals(0L, address, "Direct buffer should have a non-zero address")
        assertTrue(address > 0, "Direct buffer address should be positive")
    }
}
