package bench

import bench.mqtt.Text
import bench.pb.KpOrder
import bench.pb.bcOrder
import bench.pb.toFull
import bench.pb.toKx
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import java.lang.management.ManagementFactory
import kotlin.test.Test

/** Diagnostic: where kotlinx ProtoBuf's per-message allocation comes from (printed, not asserted). */
@OptIn(ExperimentalSerializationApi::class)
class KxProtoAllocProbe {
    @Test
    @Suppress("ktlint:standard:backing-property-naming") // `val _ =` drops an answer on purpose
    fun probe() {
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val o = bcOrder(1, Text.ASCII)
        val variants =
            mapOf(
                "full" to o.toFull().toByteArray(),
                "noTags" to o.copy(tags = emptyList()).toFull().toByteArray(),
                "noItems" to o.copy(items = emptyList()).toFull().toByteArray(),
                "noLists" to o.copy(items = emptyList(), tags = emptyList()).toFull().toByteArray(),
            )
        for ((name, bytes) in variants) {
            repeat(20_000) { val _ = ProtoBuf.decodeFromByteArray(KpOrder.serializer(), bytes) }
            val t = Thread.currentThread().id
            val before = mx.getThreadAllocatedBytes(t)
            val n = 20_000
            val t0 = System.nanoTime()
            repeat(n) { val _ = ProtoBuf.decodeFromByteArray(KpOrder.serializer(), bytes) }
            val ns = (System.nanoTime() - t0) / n
            println("kx-probe $name: ${(mx.getThreadAllocatedBytes(t) - before) / n} B/msg, $ns ns/msg, ${bytes.size} B")
        }
    }
}
