package com.ditchoom.buffer.codec.test.lent

import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import kotlinx.validation.api.dump
import kotlinx.validation.api.filterOutAnnotated
import kotlinx.validation.api.filterOutNonPublic
import kotlinx.validation.api.loadApiFromJvmClasses
import java.io.File
import java.io.InputStream
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The generated types, and the value types whose wire contracts they call, publish exactly what the
 * hand-written mqtt b9134f6 publishes for the same types: no more, no less. Members behind the
 * protocol's opt-in marker (`@MqttCodecInternals`) are left out on both sides, so an unchecked entry
 * point is allowed only where the hand-written code puts it behind that marker.
 *
 * Both sides are dumped by the binary-compatibility-validator's own code, then the packages are
 * folded to `mqtt/`, the value-class mangling suffixes (which hash the package) are dropped, and so are
 * private constructors' synthetic accessors. The baseline is then mqtt's committed `.api` for these types
 * minus its three opt-in members (`PacketId.unchecked`, `Delivery.fromWire`, `Delivery.headerFlags`).
 *
 * The baseline `lent-baseline/mqtt-b9134f6.api` is regenerated from an mqtt checkout at b9134f6 whose
 * `mqtt-core` and `mqtt-v5` jvm jars are built: `LENT_MQTT_CHECKOUT=~/git/mqtt ./gradlew
 * :buffer-codec-test:jvmTest --tests '*LentApiSurfaceTest*'`.
 */
class LentApiSurfaceTest {
    @Test
    fun generatedAndContractTypesPublishTheHandWrittenSurface() {
        val baseline = File(System.getProperty("lent.baseline"), "mqtt-b9134f6.api")
        System.getenv("LENT_MQTT_CHECKOUT")?.let { checkout ->
            val jars =
                listOf("mqtt-core", "mqtt-v5").map { m ->
                    File(checkout, "$m/build/libs").listFiles()!!.single { it.name.startsWith("$m-jvm") }
                }
            baseline.writeText(surface(jars.flatMap { classesOf(it) }, HAND_PACKAGES, HAND_MARKER))
        }
        val ours = surface(classesOf(PacketId::class.java) + classesOf(Mqtt5Publish::class.java), OUR_PACKAGES, OUR_MARKER)
        val expected = byClass(baseline.readText())
        // The stale-head check is the one member the hand-written head has no counterpart for: the
        // inline `withX` accessors call it, so it is published (as @PublishedApi internal).
        val actual = byClass(ours).mapValues { (_, members) -> members.filterNot { STALE_CHECK in it }.toSet() }
        val problems =
            (expected.keys + actual.keys).sorted().mapNotNull { c ->
                val e = expected[c].orEmpty()
                val a = actual[c].orEmpty()
                val extra = a - e
                val missing = e - a
                if (extra.isEmpty() && missing.isEmpty()) {
                    null
                } else {
                    buildString {
                        append(c)
                        extra.forEach { append("\n    published, not by hand: ").append(it) }
                        missing.forEach { append("\n    missing: ").append(it) }
                    }
                }
            }
        if (problems.isNotEmpty()) fail("public API differs from mqtt b9134f6:\n" + problems.joinToString("\n"))
        assertTrue(expected.keys.size >= SCOPE.size, "the baseline covers ${expected.keys}")
    }

    private class ClassFile(
        val name: String,
        val open: () -> InputStream,
    )

    private fun classesOf(jar: File): List<ClassFile> {
        val file = JarFile(jar)
        return file
            .entries()
            .toList()
            .filter { it.name.endsWith(".class") }
            .map { e -> ClassFile(e.name.removeSuffix(".class"), { file.getInputStream(e) }) }
    }

    /** Every class file in [anchor]'s package directory. */
    private fun classesOf(anchor: Class<*>): List<ClassFile> {
        val root =
            File(
                anchor.protectionDomain.codeSource.location
                    .toURI(),
            )
        val dir = File(root, anchor.packageName.replace('.', '/'))
        return dir.listFiles()!!.filter { it.name.endsWith(".class") }.map { f ->
            ClassFile(f.relativeTo(root).path.removeSuffix(".class"), { f.inputStream() })
        }
    }

    /** The BCV dump of the [SCOPE] classes in [packages], without members marked [marker], normalized. */
    private fun surface(
        classes: List<ClassFile>,
        packages: List<String>,
        marker: String,
    ): String {
        val api =
            classes
                .filter { c -> packages.any { c.name.startsWith(it) && '/' !in c.name.removePrefix(it) } && inScope(c.name, packages) }
                .asSequence()
                .map { it.open() }
                .loadApiFromJvmClasses()
                .filterOutNonPublic()
                .filterOutAnnotated(setOf(marker))
        val text = api.dump(StringBuilder()).toString()
        return normalize(text, packages)
    }

    /** A [GENERATED] name counts only from the last package, the generated one; mqtt's own same-named class lives in its own package. */
    private fun inScope(
        name: String,
        packages: List<String>,
    ): Boolean {
        val p = packages.first { name.startsWith(it) }
        val simple = name.removePrefix(p).substringBefore('$')
        return when (simple) {
            in GENERATED -> packages === HAND_PACKAGES || p == packages.last()
            in CONTRACT_TYPES -> p != OUR_PACKAGES.last()
            else -> false
        }
    }

    private fun normalize(
        text: String,
        packages: List<String>,
    ): String {
        var t = text
        for (p in packages) t = t.replace(p, "mqtt/")
        // A value-class mangling suffix hashes the parameter types' package: drop it on both sides.
        t = t.replace(Regex("""(fun \S+?)-[A-Za-z0-9_-]{7} \("""), "$1 (")
        // A private constructor's synthetic accessor is not callable; mqtt's committed .api leaves it out too.
        return t.replace(Regex("""\n\tpublic synthetic fun <init> \([^)]*DefaultConstructorMarker;\)V"""), "")
    }

    /** class header -> member lines. */
    private fun byClass(dump: String): Map<String, Set<String>> =
        dump
            .split(Regex("""\n\}\n*"""))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .associate { block ->
                val lines = block.lines()
                lines.first().removeSuffix(" {") to lines.drop(1).map { it.trim() }.toSet()
            }

    private companion object {
        /** Value types the generated code reaches through a wire contract. */
        val CONTRACT_TYPES =
            setOf(
                "PacketId",
                "Delivery",
                "Retain",
                "PubAckReason",
                "DisconnectReason",
                "TextProperty",
                "BinaryProperty",
                "Interval",
                "TopicAlias",
                "PayloadFormat",
                "UserProperties",
                "SubscriptionIdentifiers",
            )

        /** Generated types with a hand-written type of the same name. `Mqtt5Frames` has none: mqtt's `MqttFrames` serves both versions. */
        val GENERATED =
            setOf(
                "Mqtt5Publish",
                "Mqtt5PublishHead",
                "Mqtt5PublishAck",
                "Mqtt5PubAckKind",
                "Mqtt5Disconnect",
                "PublishProperties",
                "AckProperties",
                "DisconnectProperties",
            )

        val SCOPE = CONTRACT_TYPES + GENERATED

        // Ours: the oracle copy, then the generated package, which is where GENERATED names are taken from.
        val OUR_PACKAGES = listOf("com/ditchoom/buffer/codec/test/lent/mqtt/", "com/ditchoom/buffer/codec/test/lent/gen/")
        val HAND_PACKAGES = listOf("com/ditchoom/mqtt/core/", "com/ditchoom/mqtt/v5/")
        const val STALE_CHECK = " fresh-impl (JLcom/ditchoom/buffer/ReadBuffer;)V"
        const val OUR_MARKER = "com/ditchoom/buffer/codec/test/lent/mqtt/MqttCodecInternals"
        const val HAND_MARKER = "com/ditchoom/mqtt/core/MqttCodecInternals"
    }
}
