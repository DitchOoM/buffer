@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every operation that takes an offset, a length or both refuses each pair that does not fit, on every kind of buffer: negative
 * ones, ones past the limit, and ones whose sum is larger than an Int. Nothing is written by an operation that is refused, and the
 * position stays where it was.
 */
class RangeCheckTests {
    private class Operation(
        val name: String,
        val run: (PlatformBuffer, Int, Int) -> Unit,
    )

    private val source =
        BufferFactory
            .managed()
            .allocate(LIMIT.bytes)
            .apply { fill(1) }
            .apply { resetForRead() }

    private fun room() = BufferFactory.managed().allocate((4 * SIZE).bytes)

    private val ranges =
        listOf(
            Operation("slice") { b, at, n -> b.slice(at, n) },
            Operation("hashRange") { b, at, n -> b.hashRange(at, n) },
            Operation("crc32") { b, at, n -> b.crc32(at, n) },
            Operation("regionEquals, this") { b, at, n -> b.regionEquals(at, source, 0, n) },
            Operation("regionEquals, the other") { b, at, n -> source.regionEquals(0, b, at, n) },
            Operation("encodeHexInto") { b, at, n -> b.encodeHexInto(room(), at, n) },
            Operation("decodeHexInto") { b, at, n -> b.decodeHexInto(room(), at, n) },
            Operation("toHexString") { b, at, n -> b.toHexString(at, n) },
            Operation("encodeBase64Into") { b, at, n -> b.encodeBase64Into(room(), at, n) },
            Operation("decodeBase64Into") { b, at, n -> b.decodeBase64Into(room(), at, n) },
            Operation("validateUtf8") { b, at, n -> b.validateUtf8(at, n) },
            Operation("fill") { b, at, n -> b.fill(at, n, 9) },
            Operation("moveWithin, from") { b, at, n -> b.moveWithin(at, 0, n) },
            Operation("moveWithin, to") { b, at, n -> b.moveWithin(0, at, n) },
            Operation("set, a range") { b, at, n -> b.set(at, source, 0, n) },
            Operation("set, the source's range") { b, at, n -> room().set(0, b, at, n) },
            Operation("write, the source's range") { b, at, n -> room().write(b, at, n) },
            Operation("write, from elsewhere") { b, at, n -> b.write(source, at, n) },
            Operation("ReadView.over") { b, at, n -> ReadView().over(b, at, n) { it.remaining() } },
        )

    private val indexed =
        listOf(
            1 to Operation("get") { b, at, _ -> b[at] },
            2 to Operation("getShort") { b, at, _ -> b.getShort(at) },
            4 to Operation("getInt") { b, at, _ -> b.getInt(at) },
            8 to Operation("getLong") { b, at, _ -> b.getLong(at) },
            4 to Operation("getFloat") { b, at, _ -> b.getFloat(at) },
            8 to Operation("getDouble") { b, at, _ -> b.getDouble(at) },
            1 to Operation("set(byte)") { b, at, _ -> b[at] = 9.toByte() },
            2 to Operation("set(short)") { b, at, _ -> b[at] = 9.toShort() },
            4 to Operation("set(int)") { b, at, _ -> b[at] = 9 },
            8 to Operation("set(long)") { b, at, _ -> b[at] = 9L },
            4 to Operation("set(float)") { b, at, _ -> b[at] = 9f },
            8 to Operation("set(double)") { b, at, _ -> b[at] = 9.0 },
        )

    private val lengths =
        listOf(
            Operation("readText") { b, _, n -> b.readText(n) },
            Operation("readText, lenient") { b, _, n -> b.readText(n, Utf8.Lenient) },
            Operation("readInto, the length") { b, _, n -> b.readInto(ByteArray(4 * SIZE), 0, n) },
            Operation("writeBytes, the length") { b, _, n -> b.writeBytes(ByteArray(4 * SIZE), 0, n) },
        )

    /** An array's range: a copy by address does not see the array's end by itself. */
    private val arrays =
        listOf(
            Operation("readInto, the array") { b, at, n -> b.readInto(ByteArray(ARRAY), at, n) },
            Operation("writeBytes, the array") { b, at, n -> b.writeBytes(ByteArray(ARRAY), at, n) },
        )

    private fun kinds(): List<Pair<String, PlatformBuffer>> {
        val big = 3 * SIZE
        val kinds = ArrayList<Pair<String, PlatformBuffer>>()
        val factories =
            listOf(
                "default" to BufferFactory.Default,
                "managed" to BufferFactory.managed(),
                "deterministic" to BufferFactory.deterministic(),
                "shared" to BufferFactory.shared(),
            )
        for (order in listOf(ByteOrder.BIG_ENDIAN, ByteOrder.LITTLE_ENDIAN)) {
            for ((name, factory) in factories) {
                kinds += "$name $order" to factory.allocate(SIZE.bytes, order)
                kinds += "$name $order, slice" to factory.allocate(big.bytes, order).slice(SIZE, SIZE, order)
            }
            kinds += "wrapped array $order" to BufferFactory.Default.wrap(ByteArray(SIZE), order)
            kinds += "secure $order" to BufferFactory.managed().secure().allocate(SIZE.bytes, order)
        }
        return kinds
    }

    /** What is wrong with how [operation] took a range that does not fit, or nothing. */
    private fun problems(
        kind: String,
        buffer: PlatformBuffer,
        operation: Operation,
        at: Int,
        length: Int,
    ): List<String> {
        for (i in 0 until SIZE) buffer[i] = CONTENT
        buffer.setLimit(LIMIT)
        buffer.position(START)
        val refused =
            try {
                operation.run(buffer, at, length)
                false
            } catch (_: BufferUnderflowException) {
                true
            } catch (_: BufferOverflowException) {
                true
            } catch (_: IndexOutOfBoundsException) {
                true
            } catch (_: IllegalArgumentException) {
                true
            }
        val moved = buffer.position() != START || buffer.limit() != LIMIT
        buffer.position(0)
        buffer.setLimit(SIZE)
        val changed = (0 until SIZE).any { buffer[it] != CONTENT }
        val call = "$kind: ${operation.name}($at, $length)"
        return buildList {
            if (!refused) add("$call went through")
            if (moved) add("$call moved the position")
            if (changed) add("$call wrote")
        }
    }

    private fun assertRefusedOnEveryKind(calls: List<Triple<Operation, Int, Int>>) {
        val problems = ArrayList<String>()
        for ((kind, buffer) in kinds()) {
            for ((operation, at, length) in calls) problems += problems(kind, buffer, operation, at, length)
            buffer.freeNativeMemory()
        }
        assertEquals(emptyList(), problems.take(SHOWN), "${problems.size} in all")
    }

    @Test
    fun aRangeThatDoesNotFitIsRefused() =
        assertRefusedOnEveryKind(ranges.flatMap { operation -> BAD.map { (at, length) -> Triple(operation, at, length) } })

    @Test
    fun anIndexThatDoesNotFitIsRefused() =
        assertRefusedOnEveryKind(
            indexed.flatMap { (width, operation) ->
                val past = (0..width).map { Int.MAX_VALUE - it }
                (listOf(Int.MIN_VALUE, -width, -1, LIMIT - width + 1, LIMIT) + past).map { Triple(operation, it, width) }
            },
        )

    @Test
    fun aLengthThatDoesNotFitIsRefused() {
        val bad = listOf(Int.MIN_VALUE, Int.MIN_VALUE + START, -START, -1, LIMIT - START + 1, Int.MAX_VALUE - START, Int.MAX_VALUE)
        assertRefusedOnEveryKind(lengths.flatMap { operation -> bad.map { Triple(operation, 0, it) } })
    }

    @Test
    fun anArraysRangeThatDoesNotFitIsRefused() {
        // The lengths fit the buffer: only the array is too short.
        val bad = listOf(ARRAY to 1, ARRAY - 7 to 8, -1 to 1, -8 to 8, Int.MAX_VALUE to 1, Int.MAX_VALUE - 7 to 8, Int.MIN_VALUE to 8)
        assertRefusedOnEveryKind(arrays.flatMap { operation -> bad.map { (at, length) -> Triple(operation, at, length) } })
    }

    private companion object {
        const val SIZE = 64
        const val START = 8
        const val LIMIT = 48
        const val ARRAY = 16
        const val SHOWN = 25
        const val CONTENT: Byte = 0x61

        /** Pairs of an offset and a length that do not lie inside `[0, LIMIT)`; the lengths are multiples of 4 where that is possible. */
        val BAD =
            listOf(
                Int.MAX_VALUE to 4,
                Int.MAX_VALUE - 3 to 4,
                Int.MAX_VALUE - 7 to 8,
                Int.MAX_VALUE - 7 to 16,
                4 to Int.MAX_VALUE - 3,
                Int.MAX_VALUE to Int.MAX_VALUE,
                Int.MAX_VALUE - 3 to Int.MAX_VALUE - 3,
                1 shl 30 to (1 shl 30),
                LIMIT to 4,
                LIMIT - 2 to 4,
                0 to LIMIT + 4,
                -1 to 4,
                -8 to 8,
                0 to -4,
                4 to -4,
                Int.MIN_VALUE to 4,
                Int.MIN_VALUE to Int.MIN_VALUE,
                0 to Int.MIN_VALUE,
            )
    }
}
