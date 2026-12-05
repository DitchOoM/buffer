@file:Suppress("NoByteArrayInProd")

package com.ditchoom.buffer.codec.test.lent.bench

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.PlatformBuffer
import com.ditchoom.buffer.ReadBuffer
import com.ditchoom.buffer.codec.test.lent.mqtt.Delivery
import com.ditchoom.buffer.codec.test.lent.mqtt.MqttFrames
import com.ditchoom.buffer.codec.test.lent.mqtt.PacketId
import com.ditchoom.buffer.codec.test.lent.mqtt.ProtocolVersion
import com.ditchoom.buffer.codec.test.lent.mqtt.ReasonCode
import com.ditchoom.buffer.codec.test.lent.mqtt.Retain
import com.ditchoom.buffer.codec.test.lent.mqtt.TopicAlias
import java.lang.management.ManagementFactory
import com.ditchoom.buffer.codec.test.lent.gen.AckProperties as GAckProperties
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Disconnect as GDisconnect
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Frames as GFrames
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5PubAckKind as GAckKind
import com.ditchoom.buffer.codec.test.lent.gen.Mqtt5Publish as GPublish
import com.ditchoom.buffer.codec.test.lent.gen.PublishProperties as GPublishProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.AckProperties as HAckProperties
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Disconnect as HDisconnect
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5PubAckKind as HAckKind
import com.ditchoom.buffer.codec.test.lent.mqtt.Mqtt5Publish as HPublish
import com.ditchoom.buffer.codec.test.lent.mqtt.PublishProperties as HPublishProperties

/*
 * Generated (lent-head schemas) against hand-written (mqtt alpha04 b9134f6, the oracle copy) and a
 * floor: the same frames walked with only the loads the decode must make (header, lengths, ids,
 * and every topic byte, 8 at a time), with no validation. Encode floor: the same bytes written from
 * pre-encoded parts. Interleaved: the order rotates every round. Median [range] over the rounds.
 */

private val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
private const val TOPIC = "sensors/kitchen/temperature"
private val TOPIC_BYTES = TOPIC.encodeToByteArray()
private var sink = 0L

private class Case(
    val name: String,
    val bytes: ByteArray,
    val count: Int,
    val runs: List<Pair<String, (ReadBuffer, PlatformBuffer) -> Unit>>,
)

/**
 * Mixed: every case one after another in this JVM, as an app runs (shared JDK code such as
 * `String.charAt` carries every earlier case's profile). Isolated: each case in a fresh JVM.
 */
private enum class Mode { Both, Mixed, Isolated }

fun main(args: Array<String>) {
    val opts = args.associate { it.substringBefore('=') to it.substringAfter('=') }
    val n = opts["n"]?.toInt() ?: 10_000
    val rounds = opts["rounds"]?.toInt() ?: 21
    val warm = opts["warmup"]?.toInt() ?: 8
    val only = opts["only"]?.replace('_', ' ')
    val cases = cases(n).withIndex().filter { only == null || it.value.name.contains(only) }
    // A child of an isolated run measures the one case it was given.
    opts["case"]?.toInt()?.let { index ->
        measure(cases.single { it.index == index }.value, rounds, warm)
        return
    }
    val mode = opts["mode"]?.let { m -> Mode.entries.single { it.name.equals(m, ignoreCase = true) } } ?: Mode.Both
    println("jvm=${System.getProperty("java.vm.version")} n=$n rounds=$rounds warmup=$warm")
    if (mode != Mode.Isolated) {
        println("-- mixed: every case in this JVM")
        for (case in cases) measure(case.value, rounds, warm)
    }
    if (mode != Mode.Mixed) {
        println("-- isolated: each case in a fresh JVM")
        val java =
            ProcessHandle
                .current()
                .info()
                .command()
                .orElseThrow()
        val jvmArgs = ManagementFactory.getRuntimeMXBean().inputArguments
        for (case in cases) {
            val command =
                listOf(java) + jvmArgs +
                    listOf("-cp", System.getProperty("java.class.path"), "com.ditchoom.buffer.codec.test.lent.bench.LentBenchKt") +
                    args.filterNot { it.startsWith("mode=") } + "case=${case.index}"
            val child = ProcessBuilder(command).redirectErrorStream(true).start()
            child.inputStream.bufferedReader().forEachLine { if (it.startsWith("==") || it.startsWith("  ")) println(it) }
            check(child.waitFor() == 0) { "isolated ${case.value.name}: exit ${child.exitValue()}" }
        }
    }
    if (sink == 42L) println(sink)
}

private fun measure(
    case: Case,
    rounds: Int,
    warm: Int,
) {
    val input = BufferFactory.Default.allocate(case.bytes.size)
    input.writeBytes(case.bytes)
    input.resetForRead()
    val out = BufferFactory.Default.allocate(case.bytes.size * 2 + 1024)
    val times = case.runs.associate { it.first to ArrayList<Double>() }
    val bytes = case.runs.associate { it.first to ArrayList<Double>() }
    for (r in 0 until warm + rounds) {
        val order = case.runs.indices.map { case.runs[(it + r) % case.runs.size] }
        for ((name, run) in order) {
            input.position(0)
            out.resetForWrite()
            val a0 = threads.currentThreadAllocatedBytes
            val t0 = System.nanoTime()
            run(input, out)
            val t1 = System.nanoTime()
            val a1 = threads.currentThreadAllocatedBytes
            if (r >= warm) {
                times.getValue(name).add((t1 - t0).toDouble() / case.count)
                bytes.getValue(name).add((a1 - a0).toDouble() / case.count)
            }
        }
    }
    println("== ${case.name} (${case.bytes.size / case.count} B/msg)")
    for ((name, _) in case.runs) {
        val t = times.getValue(name).sorted()
        val b = bytes.getValue(name).sorted()
        println("  %-14s %7.1f ns [%6.1f - %6.1f]   %6.1f B/msg".format(name, t[t.size / 2], t.first(), t.last(), b[b.size / 2]))
    }
}

private fun concat(
    n: Int,
    all: (PlatformBuffer) -> Unit,
): ByteArray {
    val b = BufferFactory.Default.allocate(n * 1400 + 64)
    all(b)
    b.resetForRead()
    return b.readByteArray(b.remaining())
}

private fun payload(size: Int): PlatformBuffer {
    val p = BufferFactory.Default.allocate(size)
    repeat(size) { p.writeByte((it * 31).toByte()) }
    p.resetForRead()
    return p
}

private fun buffer(b: ByteArray): PlatformBuffer {
    val p = BufferFactory.Default.allocate(b.size)
    p.writeBytes(b)
    p.resetForRead()
    return p
}

private inline fun handFrames(
    input: ReadBuffer,
    each: (com.ditchoom.buffer.codec.test.lent.mqtt.FixedHeader) -> Unit,
) {
    while (input.remaining() > 0) {
        MqttFrames.peek(input, ProtocolVersion.V5, Int.MAX_VALUE).fold(
            ready = { f ->
                each(f)
                input.position(input.position() + f.totalBytes)
            },
            needAtLeast = { error("whole") },
        )
    }
}

private inline fun genFrames(
    input: ReadBuffer,
    each: (com.ditchoom.buffer.codec.wire.FixedHeader) -> Unit,
) {
    while (input.remaining() > 0) {
        GFrames.peek(input, Int.MAX_VALUE).fold(
            { f ->
                each(f)
                input.position(input.position() + f.totalBytes)
            },
            { error("whole") },
        )
    }
}

/** The floor's frame walk: first byte and remaining length, no type or flag rules, no limit. */
private inline fun floorFrames(
    input: ReadBuffer,
    each: (start: Int, first: Int, body: Int, remaining: Int) -> Unit,
) {
    var start = input.position()
    val end = input.limit()
    while (start < end) {
        val first = input[start].toInt() and 0xFF
        var remaining = 0
        var shift = 0
        var i = start + 1
        while (true) {
            val b = input[i++].toInt()
            remaining = remaining or ((b and 0x7F) shl shift)
            if (b >= 0) break
            shift += 7
        }
        each(start, first, i, remaining)
        start = i + remaining
    }
    input.position(end)
}

/** Loads every byte of [length] at [at], 8 at a time: what a text check must touch. */
private fun touch(
    input: ReadBuffer,
    at: Int,
    length: Int,
): Long {
    var x = 0L
    var i = at
    val end = at + length
    while (i + 8 <= end) {
        x = x xor input.getLongUnchecked(i)
        i += 8
    }
    while (i < end) x = x xor input.getUnchecked(i++).toLong()
    return x
}

private fun cases(n: Int): List<Case> {
    val list = ArrayList<Case>()
    val ids = Array(n) { Delivery.atLeastOnce(PacketId.of(1 + it % 65000)) }
    val topicBuf = buffer(TOPIC_BYTES)
    for (size in intArrayOf(16, 1024)) {
        val pay = payload(size)
        val bytes = concat(n) { b -> for (d in ids) HPublish.encodeInto(b, d, Retain.NotRetained, TOPIC, HPublishProperties.None, pay) }
        list +=
            Case(
                "decode 5.0 PUBLISH QoS1 $size B (in place)",
                bytes,
                n,
                listOf(
                    "hand-written" to { input, _ ->
                        handFrames(input) { f ->
                            val h = HPublish.head(input, f)
                            sink += h.delivery.fold({ 0 }, { id, _ -> id.value }) + h.withTopic(input) { it.remaining() } +
                                h.withPayload(input) { it.remaining() }
                        }
                    },
                    "generated" to { input, _ ->
                        genFrames(input) { f ->
                            val h = GPublish.head(input, f)
                            sink += h.delivery.fold({ 0 }, { id, _ -> id.value }) + h.withTopic(input) { it.remaining() } +
                                h.withPayload(input) { it.remaining() }
                        }
                    },
                    "floor" to { input, _ ->
                        floorFrames(input) { _, first, body, remaining ->
                            val topicLength = input.getShort(body).toInt() and 0xFFFF
                            var p = body + 2 + topicLength
                            val id = if (first and 0x06 != 0) (input.getShort(p).toInt() and 0xFFFF).also { p += 2 } else 0
                            val propertiesLength = input[p].toInt()
                            p += 1 + propertiesLength
                            sink += id + topicLength + (body + remaining - p) + touch(input, body + 2, topicLength)
                        }
                    },
                ),
            )
        list +=
            Case(
                "encode 5.0 PUBLISH QoS1 $size B",
                bytes,
                n,
                listOf(
                    "hand-written" to
                        { _, out -> for (d in ids) HPublish.encodeInto(out, d, Retain.NotRetained, TOPIC, HPublishProperties.None, pay) },
                    "generated" to
                        { _, out -> for (d in ids) GPublish.encodeInto(out, d, Retain.NotRetained, TOPIC, GPublishProperties.None, pay) },
                    "floor" to { _, out ->
                        val remaining = 2 + TOPIC_BYTES.size + 2 + 1 + size
                        for (d in ids) {
                            out.writeByte(0x32)
                            if (remaining < 128) {
                                out.writeByte(remaining.toByte())
                            } else {
                                out.writeByte(((remaining and 0x7F) or 0x80).toByte())
                                out.writeByte((remaining ushr 7).toByte())
                            }
                            out.writeShort(TOPIC_BYTES.size.toShort())
                            out.write(topicBuf)
                            topicBuf.position(0)
                            out.writeShort(d.fold({ 0 }, { id, _ -> id.value }).toShort())
                            out.writeByte(0)
                            out.write(pay)
                            pay.position(0)
                        }
                    },
                ),
            )
    }
    run {
        val pay = payload(16)
        val hProps = HPublishProperties.None.withTopicAlias(TopicAlias.of(7))
        val gProps = GPublishProperties.None.withTopicAlias(TopicAlias.of(7))
        val bytes = concat(n) { b -> for (d in ids) HPublish.encodeInto(b, d, Retain.NotRetained, "", hProps, pay) }
        list +=
            Case(
                "decode 5.0 PUBLISH alias 16 B",
                bytes,
                n,
                listOf(
                    "hand-written" to { input, _ ->
                        handFrames(input) { f ->
                            val h = HPublish.head(input, f)
                            sink += h.topicAlias(input).fold({ 0 }, { it }) + h.withPayload(input) { it.remaining() }
                        }
                    },
                    "generated" to { input, _ ->
                        genFrames(input) { f ->
                            val h = GPublish.head(input, f)
                            sink += h.topicAlias(input).fold({ 0 }, { it }) + h.withPayload(input) { it.remaining() }
                        }
                    },
                    "floor" to { input, _ ->
                        floorFrames(input) { _, _, body, remaining ->
                            val topicLength = input.getShort(body).toInt() and 0xFFFF
                            var p = body + 2 + topicLength + 2
                            val propertiesLength = input[p].toInt()
                            val alias = input.getShort(p + 2).toInt() and 0xFFFF
                            p += 1 + propertiesLength
                            sink += alias + (body + remaining - p)
                        }
                    },
                ),
            )
        list +=
            Case(
                "encode 5.0 PUBLISH alias 16 B",
                bytes,
                n,
                listOf(
                    "hand-written" to { _, out -> for (d in ids) HPublish.encodeInto(out, d, Retain.NotRetained, "", hProps, pay) },
                    "generated" to { _, out -> for (d in ids) GPublish.encodeInto(out, d, Retain.NotRetained, "", gProps, pay) },
                    "floor" to { _, out ->
                        for (d in ids) {
                            out.writeByte(0x32)
                            out.writeByte((2 + 2 + 4 + 16).toByte())
                            out.writeShort(0)
                            out.writeShort(d.fold({ 0 }, { id, _ -> id.value }).toShort())
                            out.writeByte(3)
                            out.writeByte(0x23)
                            out.writeShort(7)
                            out.write(pay)
                            pay.position(0)
                        }
                    },
                ),
            )
    }
    run {
        // The case above encodes every message from ONE payload buffer (the payload is aliased across messages).
        // This one gives each message its own payload buffer, so the two modes of the alias encode can be told apart.
        val pays = Array(n) { payload(16) }
        val hProps = HPublishProperties.None.withTopicAlias(TopicAlias.of(7))
        val gProps = GPublishProperties.None.withTopicAlias(TopicAlias.of(7))
        val bytes =
            concat(
                n,
            ) { b -> for (i in 0 until n) HPublish.encodeInto(b, ids[i], Retain.NotRetained, "", hProps, pays[i].also { it.position(0) }) }
        list +=
            Case(
                "encode 5.0 PUBLISH alias 16 B distinct payloads",
                bytes,
                n,
                listOf(
                    "hand-written" to { _, out ->
                        for (i in 0 until n) {
                            HPublish.encodeInto(
                                out,
                                ids[i],
                                Retain.NotRetained,
                                "",
                                hProps,
                                pays[i].also { it.position(0) },
                            )
                        }
                    },
                    "generated" to { _, out ->
                        for (i in 0 until n) {
                            GPublish.encodeInto(
                                out,
                                ids[i],
                                Retain.NotRetained,
                                "",
                                gProps,
                                pays[i].also { it.position(0) },
                            )
                        }
                    },
                ),
            )
    }
    run {
        val idList = Array(n) { PacketId.of(1 + it % 65000) }
        val bytes = concat(n) { b -> for (id in idList) HAckKind.PubAck.encodeInto(b, id, ReasonCode.Success, HAckProperties.None) }
        list +=
            Case(
                "walk frames only (PUBACK stream)",
                bytes,
                n,
                listOf(
                    "hand-written" to { input, _ -> handFrames(input) { f -> sink += f.totalBytes } },
                    "generated" to { input, _ -> genFrames(input) { f -> sink += f.totalBytes } },
                    "floor" to { input, _ -> floorFrames(input) { _, _, _, remaining -> sink += remaining } },
                    "position only" to { input, _ ->
                        while (input.remaining() > 0) {
                            sink += input[input.position()]
                            input.position(input.position() + 4)
                        }
                    },
                ),
            )
    }
    run {
        val idList = Array(n) { PacketId.of(1 + it % 65000) }
        val bytes = concat(n) { b -> for (id in idList) HAckKind.PubAck.encodeInto(b, id, ReasonCode.Success, HAckProperties.None) }
        list +=
            Case(
                "decode 5.0 PUBACK",
                bytes,
                n,
                listOf(
                    "hand-written" to { input, _ ->
                        handFrames(input) { f ->
                            val a = HAckKind.PubAck.decode(input, f)
                            sink += a.packetId.value + a.reason.raw + HAckKind.PubAck.properties(input, f).hashCode()
                        }
                    },
                    "generated" to { input, _ ->
                        genFrames(input) { f ->
                            val a = GAckKind.PubAck.decode(input, f)
                            sink += a.packetId.value + a.reason.raw + GAckKind.PubAck.properties(input, f).hashCode()
                        }
                    },
                    "floor" to { input, _ ->
                        floorFrames(input) { _, _, body, remaining ->
                            sink += (input.getShort(body).toInt() and 0xFFFF) + (if (remaining > 2) input[body + 2].toInt() else 0)
                        }
                    },
                ),
            )
        list +=
            Case(
                "encode 5.0 PUBACK",
                bytes,
                n,
                listOf(
                    "hand-written" to
                        { _, out -> for (id in idList) HAckKind.PubAck.encodeInto(out, id, ReasonCode.Success, HAckProperties.None) },
                    "generated" to
                        { _, out -> for (id in idList) GAckKind.PubAck.encodeInto(out, id, ReasonCode.Success, GAckProperties.None) },
                    "floor" to { _, out ->
                        for (id in idList) {
                            out.writeByte(0x40)
                            out.writeByte(2)
                            out.writeShort(id.value.toShort())
                        }
                    },
                ),
            )
    }
    run {
        val bytes = concat(n) { b -> repeat(n) { HDisconnect.Normal.encodeInto(b) } }
        list +=
            Case(
                "decode 5.0 DISCONNECT E0 00",
                bytes,
                n,
                listOf(
                    "hand-written" to { input, _ -> handFrames(input) { f -> sink += HDisconnect.decode(input, f).hashCode() } },
                    "generated" to { input, _ -> genFrames(input) { f -> sink += GDisconnect.decode(input, f).hashCode() } },
                    "floor" to { input, _ -> floorFrames(input) { _, first, _, remaining -> sink += first + remaining } },
                ),
            )
        list +=
            Case(
                "encode 5.0 DISCONNECT Normal",
                bytes,
                n,
                listOf(
                    "hand-written" to { _, out -> repeat(n) { HDisconnect.Normal.encodeInto(out) } },
                    "generated" to { _, out -> repeat(n) { GDisconnect.Normal.encodeInto(out) } },
                    "floor" to { _, out ->
                        repeat(n) {
                            out.writeByte(0xE0.toByte())
                            out.writeByte(0)
                        }
                    },
                ),
            )
    }
    return list
}
