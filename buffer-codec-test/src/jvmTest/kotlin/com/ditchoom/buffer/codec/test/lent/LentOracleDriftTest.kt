package com.ditchoom.buffer.codec.test.lent

import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.fail

/**
 * The oracle copy in `lent/mqtt` is mqtt b9134f6's `mqtt-core`, `mqtt-v5` and `mqtt-v311` code with only the package
 * and import qualifiers changed. Each file, with its package line, its `com.ditchoom.mqtt` imports and
 * every package qualifier removed, `readText` / `writeText` read back as `readString` / `writeString` (the one text name) and its whitespace collapsed, hashes to the committed
 * `lent-baseline/oracle-b9134f6.sha256`. The other changes, part of the hashed text, are [ADDED_IMPORTS] and the `ByteCount` arguments buffer 7's `allocate`, `acquire` and `WireSize` take (`.bytes`). Anything that serves the generator lives beside the schemas,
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
                ) { (name, module) -> "$name ${sha256(normalize(mqttSource(checkout, module, name)))}\n" },
            )
            for ((name, module) in FILES) {
                val theirs = normalize(mqttSource(checkout, module, name))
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
        // An unexplained pass here once went red on one run and green on the next; the failure carries each drifted file's
        // hashes, sizes and last-modified time, and the baseline's own, so the next one explains itself.
        if (drifted.isNotEmpty()) {
            fail(
                "oracle files differ from mqtt b9134f6 beyond package and import qualifiers: $drifted\n" +
                    drifted.joinToString("\n") {
                        val file = File(oracle, it)
                        "  $it: expected ${expected[it]} actual ${sha256(normalize(file.readText()))} " +
                            "bytes=${file.length()} modified=${file.lastModified()} oracleDir=${oracle.path} baseline=${hashes.path} " +
                            "baselineBytes=${hashes.length()} baselineModified=${hashes.lastModified()}"
                    },
            )
        }
    }

    private fun mqttSource(
        checkout: String,
        module: String,
        name: String,
    ): String {
        val source = File(checkout, "$module/$name").readText()
        val added = ADDED_IMPORTS[name] ?: return source
        val anchor = "import com.ditchoom.buffer.WriteBuffer\n"
        check(anchor in source) { "$name has no WriteBuffer import to add $added after" }
        return source.replace(anchor, anchor + added.joinToString("") { "import com.ditchoom.buffer.$it\n" })
    }

    private fun normalize(source: String): String =
        source
            .lines()
            .filterNot { it.startsWith("package ") || it.startsWith("import com.ditchoom.mqtt.") }
            .sortedImports()
            .joinToString("\n")
            .replace(Regex("""com\.ditchoom\.(mqtt\.(core|v5|v311)|buffer\.codec\.test\.lent\.mqtt)\s*\."""), "")
            // The oracle follows buffer 7's one text name; mqtt b9134f6 still says readString / writeString.
            .replace("readText", "readString")
            .replace("writeText", "writeString")
            .replace(Regex("""\s+"""), " ")
            .trim()

    /** The block of `import` lines in sorted order, so an added import may sit where ktlint wants it. */
    private fun List<String>.sortedImports(): List<String> {
        val first = indexOfFirst { it.startsWith("import ") }
        if (first < 0) return this
        val last = indexOfLast { it.startsWith("import ") }
        val block = subList(first, last + 1)
        return if (block.all { it.startsWith("import ") }) subList(0, first) + block.sorted() + subList(last + 1, size) else this
    }

    private fun sha256(text: String): String =
        MessageDigest
            .getInstance("SHA-256")
            .digest(text.toByteArray())
            .joinToString("") { "%02x".format(it) }

    private companion object {
        const val CORE = "mqtt-core/src/commonMain/kotlin/com/ditchoom/mqtt/core"
        const val V5 = "mqtt-v5/src/commonMain/kotlin/com/ditchoom/mqtt/v5"
        const val V311 = "mqtt-v311/src/commonMain/kotlin/com/ditchoom/mqtt/v311"

        /** Buffer 7 made these members extensions, so each oracle file that calls one imports it, after `WriteBuffer`. */
        val ADDED_IMPORTS =
            mapOf(
                "Mqtt5Control.kt" to listOf("getUnsignedShort"),
                "Mqtt5Publish.kt" to listOf("getUnsignedShort", "writeBytes"),
                "PropertyWire.kt" to listOf("getUnsignedShort"),
                "Mqtt311Control.kt" to listOf("getUnsignedShort"),
                "Mqtt311Publish.kt" to listOf("getUnsignedShort", "writeBytes"),
                // mqtt's string calls pass `Charset.UTF8`, which only buffer-text accepts
                "MqttText.kt" to listOf("text.readString", "text.writeString"),
            )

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
