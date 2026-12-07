package com.ditchoom.buffer.codec.test.lent

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The oracle copy in `lent/mqtt` is mqtt b9134f6's `mqtt-core`, `mqtt-v5` and `mqtt-v311` code with only the package
 * and import qualifiers changed. Each file, with its package line, its `com.ditchoom.mqtt` imports and
 * every package qualifier removed, its imports of `com.ditchoom.buffer` extension functions (Buffer 7 moves derived reads
 * and writes there, so the oracle imports the ones it calls) removed, and its whitespace collapsed, hashes to the committed
 * `lent-baseline/oracle-b9134f6.sha256`. Anything that serves the generator lives beside the schemas,
 * never in the oracle.
 *
 * Regenerate from an mqtt checkout at b9134f6, which also compares the text itself:
 * `LENT_MQTT_CHECKOUT=~/git/mqtt ./gradlew :buffer-codec-test:jvmTest --tests '*LentOracleDriftTest*'`.
 */
class LentOracleDriftTest {
    @Test
    fun oracleIsMqttB9134f6UpToQualifiers() {
        val oracle = File(System.getProperty("lent.oracle"))
        val hashes = File(System.getProperty("lent.baseline"), "oracle-b9134f6.sha256")
        System.getenv("LENT_MQTT_CHECKOUT")?.let { checkout ->
            val head =
                ProcessBuilder(
                    "git",
                    "-C",
                    checkout,
                    "rev-parse",
                    "--short=7",
                    "HEAD",
                ).start().inputStream.reader().readText().trim()
            assertEquals("b9134f6", head, "the mqtt checkout must be at b9134f6")
            hashes.writeText(
                FILES.entries.joinToString(
                    "",
                ) { (name, module) -> "$name ${sha256(normalize(File(checkout, "$module/$name").readText()))}\n" },
            )
            for ((name, module) in FILES) {
                val theirs = normalize(File(checkout, "$module/$name").readText())
                val ours = normalize(File(oracle, name).readText())
                if (theirs != ours) {
                    val at =
                        theirs.zip(ours).indexOfFirst { (a, b) -> a != b }.let {
                            if (it <
                                0
                            ) {
                                minOf(theirs.length, ours.length)
                            } else {
                                it
                            }
                        }
                    fail(
                        "$name differs from mqtt b9134f6 at:\n  mqtt:   ${theirs.substring(
                            at,
                        ).take(120)}\n  oracle: ${ours.substring(at).take(120)}",
                    )
                }
            }
        }
        val expected =
            hashes
                .readLines()
                .filter { it.isNotBlank() }
                .associate { it.substringBefore(' ') to it.substringAfter(' ') }
        assertEquals(FILES.keys, expected.keys, "the oracle's files")
        val drifted = FILES.keys.filter { sha256(normalize(File(oracle, it).readText())) != expected[it] }
        if (drifted.isNotEmpty()) fail("oracle files differ from mqtt b9134f6 beyond package and import qualifiers: $drifted")
    }

    private fun normalize(source: String): String =
        source
            .lines()
            .filterNot { it.startsWith("package ") || it.startsWith("import com.ditchoom.mqtt.") || EXTENSION_IMPORT.matches(it) }
            .joinToString("\n")
            .replace(Regex("""com\.ditchoom\.(mqtt\.(core|v5|v311)|buffer\.codec\.test\.lent\.mqtt)\s*\."""), "")
            .replace(Regex("""\s+"""), " ")
            .trim()

    private fun sha256(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        private val EXTENSION_IMPORT = Regex("""import com\.ditchoom\.buffer\.[a-z]\w*""")

        const val CORE = "mqtt-core/src/commonMain/kotlin/com/ditchoom/mqtt/core"
        const val V5 = "mqtt-v5/src/commonMain/kotlin/com/ditchoom/mqtt/v5"
        const val V311 = "mqtt-v311/src/commonMain/kotlin/com/ditchoom/mqtt/v311"

        val FILES =
            linkedMapOf(
                "BodyReader.kt" to CORE,
                "Failures.kt" to CORE,
                "Frames.kt" to CORE,
                "MqttText.kt" to CORE,
                "Values.kt" to CORE,
                "Mqtt5Connect.kt" to V5,
                "Mqtt5Control.kt" to V5,
                "Mqtt5Publish.kt" to V5,
                "Mqtt5Subscriptions.kt" to V5,
                "Properties.kt" to V5,
                "PropertyValues.kt" to V5,
                "PropertyWire.kt" to V5,
                "ReasonCode.kt" to V5,
                "Mqtt311Connect.kt" to V311,
                "Mqtt311Control.kt" to V311,
                "Mqtt311Publish.kt" to V311,
                "Mqtt311Subscriptions.kt" to V311,
            )
    }
}
