package com.ditchoom.buffer.codec.kotlinx

import com.ditchoom.buffer.BufferFactory
import com.ditchoom.buffer.Default
import com.ditchoom.buffer.codec.DecodeContext
import com.ditchoom.buffer.codec.EncodeContext
import com.ditchoom.buffer.codec.encodeToPlatformBuffer
import com.ditchoom.buffer.readString
import com.ditchoom.buffer.writeString
import kotlinx.serialization.json.Json
import java.lang.management.ManagementFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins what [KotlinxCodec] allocates per call, so its KDoc stays true.
 *
 * Encode is compared with the `encodeToString` route (a whole-document String, then UTF-8 into the
 * buffer), which it must stay far below; decode with `decodeFromString` over a String already in hand, which is the floor: the
 * decoded value's own object graph.
 */
class KotlinxCodecAllocationTest {
    private val threadBean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
    private val json = Json
    private val codec = json.codec<Order>()
    private val smallOrder = Order(1, "alpha", listOf("a", "b"), 2.5)
    private val largeOrder = Order(1, "x".repeat(12_000), List(3_000) { "tag-number-$it" }, 2.5)

    /** Fewest bytes per call over 8 rounds: one round can be charged a JIT compile request's own allocation. */
    private fun bytesPerCall(block: () -> Unit): Long {
        repeat(20_000) { block() }
        val thread = Thread.currentThread().id
        return (1..8).minOf {
            val before = threadBean.getThreadAllocatedBytes(thread)
            for (i in 0 until CALLS) block()
            (threadBean.getThreadAllocatedBytes(thread) - before) / CALLS
        }
    }

    private fun report(
        what: String,
        documentBytes: Int,
        streamed: Long,
        baseline: Long,
    ) = println("KXS-ALLOC $what: document=$documentBytes B streamed=$streamed B/op baseline=$baseline B/op")

    @Test
    fun encodeAllocatesAFixedBridgeWhateverTheDocumentSize() {
        val destination = BufferFactory.Default.allocate(1 shl 20)
        val streamedBytes = mutableListOf<Long>()
        for ((label, order) in listOf("small" to smallOrder, "large" to largeOrder)) {
            val text = json.encodeToString(Order.serializer(), order)
            val documentBytes = text.encodeToByteArray().size
            val streamed =
                bytesPerCall {
                    destination.resetForWrite()
                    codec.encode(destination, order, EncodeContext.Empty)
                }
            val viaString =
                bytesPerCall {
                    destination.resetForWrite()
                    destination.writeString(json.encodeToString(Order.serializer(), order))
                }
            report("encode $label", documentBytes, streamed, viaString)
            val toExactBuffer = bytesPerCall { codec.encodeToPlatformBuffer(order).freeNativeMemory() }
            println("KXS-ALLOC encode $label: encodeToPlatformBuffer (chain, exact copy)=$toExactBuffer B/op")
            assertTrue(streamed <= ENCODE_BRIDGE_BUDGET_BYTES, "encode $label: $streamed B/op, budget $ENCODE_BRIDGE_BUDGET_BYTES")
            streamedBytes += streamed
            if (documentBytes > LARGE_DOCUMENT_BYTES) {
                assertTrue(streamed < viaString / 10, "encode $label: streaming $streamed B/op vs the String route $viaString")
            }
        }
        assertTrue(streamedBytes[1] - streamedBytes[0] <= GROWTH_BUDGET_BYTES, "encode grows with the document: $streamedBytes")
    }

    @Test
    fun encodeOfASealedValueIsStreamingLevelToo() {
        val sealed = Json.codec<Drawing>()
        val destination = BufferFactory.Default.allocate(1 shl 20)
        val small = Drawing(Circle("alpha"), listOf(Circle("a"), Circle("b")))
        val large = Drawing(Circle("x".repeat(65_000)), listOf(Circle("a"), Circle("b")))
        val results = mutableListOf<Long>()
        for ((label, drawing) in listOf("small" to small, "large" to large)) {
            val documentBytes = json.encodeToString(Drawing.serializer(), drawing).encodeToByteArray().size
            val streamed =
                bytesPerCall {
                    destination.resetForWrite()
                    sealed.encode(destination, drawing, EncodeContext.Empty)
                }
            val viaString =
                bytesPerCall {
                    destination.resetForWrite()
                    destination.writeString(json.encodeToString(Drawing.serializer(), drawing))
                }
            report("encode sealed $label", documentBytes, streamed, viaString)
            results += streamed
        }
        assertTrue(results[1] - results[0] <= GROWTH_BUDGET_BYTES, "sealed encode grows with the document: $results")
        assertTrue(results[1] < SEALED_ENCODE_BUDGET_BYTES, "sealed encode: $results")
    }

    @Test
    fun decodeAllocatesOnlyTheDecodedValueAndAFixedBridge() {
        for ((label, order) in listOf("small" to smallOrder, "large" to largeOrder)) {
            val text = json.encodeToString(Order.serializer(), order)
            val documentBytes = text.encodeToByteArray().size
            val source = BufferFactory.Default.allocate(documentBytes)
            source.writeString(text)
            source.resetForRead()
            val streamed =
                bytesPerCall {
                    source.position(0)
                    assertEquals(order.id, codec.decode(source, DecodeContext.Empty).id)
                }
            val floor = bytesPerCall { assertEquals(order.id, json.decodeFromString(Order.serializer(), text).id) }
            val viaString =
                bytesPerCall {
                    source.position(0)
                    val body = source.readString(documentBytes)
                    assertEquals(order.id, json.decodeFromString(Order.serializer(), body).id)
                }
            report("decode $label", documentBytes, streamed, floor)
            println("KXS-ALLOC decode $label: via readString+decodeFromString=$viaString B/op")
            assertTrue(streamed <= floor + DECODE_BRIDGE_BUDGET_BYTES, "decode $label: $streamed B/op, floor $floor")
            // A small document costs the bridge's few objects (about 40 B more than the String route);
            // a large one is where the String route's whole-document String shows.
            if (documentBytes > LARGE_DOCUMENT_BYTES) {
                assertTrue(
                    streamed < viaString - documentBytes / 2,
                    "decode $label: streaming $streamed B/op vs the String route $viaString",
                )
            }
        }
    }

    private companion object {
        const val CALLS = 1_000
        const val LARGE_DOCUMENT_BYTES = 16 * 1024

        /** The sink, the checking encoder wrappers and the cached serializer wrapper: about 530 B measured. */
        const val ENCODE_BRIDGE_BUDGET_BYTES = 700L

        /** Scan walk plus the streaming bridge, for a sealed value: measured, with room. */
        const val SEALED_ENCODE_BUDGET_BYTES = 3_000L

        /** What a 1 000-fold larger document may add: nothing that scales with it. */
        const val GROWTH_BUDGET_BYTES = 128L

        /** A BufferedSource, its segment buffer and the bridge, over the decoded value's own graph. */
        const val DECODE_BRIDGE_BUDGET_BYTES = 1_024L
    }
}
