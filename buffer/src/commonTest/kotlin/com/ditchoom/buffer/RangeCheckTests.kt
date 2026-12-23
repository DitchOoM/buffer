@file:OptIn(InternalBufferApi::class)

package com.ditchoom.buffer

import com.ditchoom.buffer.pool.BufferPool
import com.ditchoom.buffer.pool.ByteSegments
import com.ditchoom.buffer.pool.ChainSeal
import com.ditchoom.buffer.pool.ChainedWriteBuffer
import com.ditchoom.buffer.pool.RunRelease
import com.ditchoom.buffer.pool.ThreadingMode
import com.ditchoom.buffer.pool.byteSegmentsOfRun
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every operation that takes an offset, a length or both refuses each pair that does not fit, on every kind of buffer, the core's and
 * the pools': negative ones, ones past the limit, and ones whose sum is larger than an Int. Nothing is written by an operation that is
 * refused, and the position stays where it was. `jvmTest` runs it over Unsafe's memory, `jvmFfmTest` over a memory segment's.
 */
class RangeCheckTests {
    private class Operation(
        val name: String,
        val run: (PlatformBuffer, Int, Int) -> Unit,
    )

    /** One buffer of each kind, writable, of at least [SIZE] bytes. */
    private fun kinds(): List<Pair<String, PlatformBuffer>> = coreKinds() + pooledKinds()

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
            check(buffer.capacity >= SIZE) { "$kind is too small to tell" }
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

    /** A write or a mask of a whole source: 41 bytes for the 40 that are left, from every kind of memory. */
    @Test
    fun aSourceLongerThanTheRoomIsRefused() {
        val problems = ArrayList<String>()
        for ((from, bytes) in kinds()) {
            for (i in 0 until SIZE) bytes[i] = 7.toByte()
            for ((kind, buffer) in kinds()) {
                val calls =
                    listOf(
                        Operation("write from $from") { b, _, _ -> b.write(bytes) },
                        Operation("xorMaskCopy from $from") { b, _, _ -> b.xorMaskCopy(bytes, 0x11223344, 1) },
                        Operation("xorMaskCopy, no mask, from $from") { b, _, _ -> b.xorMaskCopy(bytes, 0) },
                    )
                for (operation in calls) {
                    bytes.position(0)
                    bytes.setLimit(LIMIT - START + 1)
                    problems += problems(kind, buffer, operation, 0, LIMIT - START + 1)
                    if (bytes.position() != 0) problems += "$kind: ${operation.name} moved the source"
                }
                buffer.freeNativeMemory()
            }
            bytes.freeNativeMemory()
        }
        assertEquals(emptyList(), problems.take(SHOWN), "${problems.size} in all")
    }

    /** A limit set below the position takes the position with it: nothing is left to read, and a slice of nothing has no room. */
    @Test
    fun aLimitBelowThePositionLeavesNothing() {
        val problems = ArrayList<String>()
        for ((kind, buffer) in kinds()) {
            buffer.position(0)
            buffer.setLimit(SIZE)
            buffer.position(LIMIT)
            buffer.setLimit(START)
            problems += pastTheLimit(kind, buffer, START)
            problems += bulkOverNothing(kind, buffer, START)
            buffer.position(0)
            buffer.setLimit(SIZE)
            buffer.freeNativeMemory()
        }
        assertEquals(emptyList(), problems.take(SHOWN), "${problems.size} in all")
    }

    /**
     * The bulk functions that take no range of their own (they work on `[position, limit)`) stay inside it: on every kind of buffer,
     * including the ones that reach memory by address on native (a slice's address is its parent's plus an offset), what lies outside the
     * window is neither read (a value that straddles the limit is not found, a byte that would end the text is not seen, a difference
     * is not seen) nor written.
     */
    @Test
    fun theBulkFunctionsStayInsideThePositionAndTheLimit() {
        val problems = ArrayList<String>()
        val inside = LIMIT - START
        for ((kind, buffer) in kinds()) {
            fun prepare() {
                buffer.setLimit(SIZE)
                for (i in 0 until SIZE) buffer[i] = if (i in START until LIMIT) CONTENT else OUTSIDE
                buffer.position(START)
                buffer.setLimit(LIMIT)
            }

            fun twin(factory: BufferFactory): PlatformBuffer =
                factory.allocate(SIZE.bytes, buffer.byteOrder).also { t ->
                    for (i in 0 until SIZE) t[i] = if (i in START until LIMIT) CONTENT else OTHER
                    t.position(START)
                    t.setLimit(LIMIT)
                }

            fun holds(
                what: String,
                ok: Boolean,
            ) {
                if (!ok) problems += "$kind: $what"
            }
            prepare()
            val twin = twin(BufferFactory.managed())
            val direct = twin(BufferFactory.deterministic())
            for ((a, b) in listOf(buffer to twin, twin to buffer, buffer to direct, direct to buffer)) {
                holds("contentEquals saw outside the window", a.contentEquals(b))
                holds("mismatch saw outside the window", a.mismatch(b) == -1)
                holds("regionEquals saw outside the window", a.regionEquals(START, b, START, inside))
            }
            direct.freeNativeMemory()
            holds("crc32 differs from the same bytes elsewhere", buffer.crc32(START, inside) == twin.crc32(START, inside))
            holds("indexOf(byte) found a byte outside", buffer.indexOf(OUTSIDE) == -1)
            holds("indexOf(byte) missed the first byte", buffer.indexOf(CONTENT) == 0)
            holds("hashRange differs from the same bytes elsewhere", buffer.hashRange(START, inside) == twin.hashRange(START, inside))
            val text = CharArray(inside) { CONTENT.toInt().toChar() }.concatToString()
            holds("readText saw outside the window", buffer.readText(inside) == text)
            holds("the text left the position", buffer.position() == LIMIT)
            buffer.position(START)
            val proof = (Utf8Checked.of(buffer, START, inside) as? Utf8Check.Valid)?.proof
            holds("the window was not well-formed", proof != null)
            if (proof != null) holds("readText(proof) saw outside the window", buffer.readText(proof) == text)
            buffer.position(START)

            // A value that straddles the limit: its first bytes are the window's last, its last bytes are outside.
            buffer.setLimit(SIZE)
            val straddleShort = buffer.getShort(LIMIT - 1)
            val straddleInt = buffer.getInt(LIMIT - 2)
            val straddleLong = buffer.getLong(LIMIT - 4)
            buffer.setLimit(LIMIT)
            buffer.position(START)
            holds("indexOf(short) found a value that straddles the limit", buffer.indexOf(straddleShort) == -1)
            holds("indexOf(int) found a value that straddles the limit", buffer.indexOf(straddleInt) == -1)
            holds("indexOf(long) found a value that straddles the limit", buffer.indexOf(straddleLong) == -1)

            buffer.fill(FILL)
            holds("fill moved the position to ${buffer.position()}", buffer.position() == LIMIT)
            buffer.setLimit(SIZE)
            holds("fill wrote outside", (0 until SIZE).all { buffer[it] == (if (it in START until LIMIT) FILL else OUTSIDE) })
            prepare()
            buffer.xorMask(0x01020304, 1)
            val masked = byteArrayOf(0x02, 0x03, 0x04, 0x01)
            buffer.setLimit(SIZE)
            holds(
                "xorMask wrote outside or masked wrongly",
                (0 until SIZE).all {
                    val want = (CONTENT.toInt() xor masked[(it - START) and 3].toInt()).toByte()
                    buffer[it] == (if (it in START until LIMIT) want else OUTSIDE)
                },
            )
            buffer.freeNativeMemory()
        }
        assertEquals(emptyList(), problems.take(SHOWN), "${problems.size} in all")
    }

    /** A buffer of its own over [inner] that takes the library's body of every bulk function and names an array of [ARRAY] bytes as its memory. */
    private class WithAShortArray(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner,
        ManagedMemoryAccess {
        override val backingArray = ByteArray(ARRAY)
        override val arrayOffset = 0

        override fun contentEquals(other: ReadBuffer) = super<PlatformBuffer>.contentEquals(other)

        override fun mismatch(other: ReadBuffer) = super<PlatformBuffer>.mismatch(other)

        override fun indexOf(byte: Byte) = super<PlatformBuffer>.indexOf(byte)

        override fun xorMask(
            mask: Int,
            maskOffset: Int,
        ) = super<PlatformBuffer>.xorMask(mask, maskOffset)
    }

    /** A buffer may name an array shorter than its limit: the answers are those of the buffer's own bytes. */
    @Test
    fun anArrayShorterThanTheLimitGivesTheBuffersOwnAnswers() {
        fun bytes() = BufferFactory.managed().allocate(SIZE.bytes).apply { for (i in 0 until SIZE) this[i] = (i + 1).toByte() }
        val same = bytes()
        val short = WithAShortArray(bytes())
        assertEquals(true, short.contentEquals(same), "contentEquals")
        assertEquals(true, same.contentEquals(short), "contentEquals as the other")
        assertEquals(-1, short.mismatch(same), "mismatch")
        assertEquals(true, short.regionEquals(ARRAY, same, ARRAY, ARRAY), "regionEquals")
        assertEquals(ARRAY + 1, short.indexOf((ARRAY + 2).toByte()), "indexOf(byte)")
        assertEquals(ARRAY, short.indexOf(same.getInt(ARRAY), aligned = true), "indexOf(int)")
        assertEquals(same.hashRange(ARRAY, ARRAY), short.hashRange(ARRAY, ARRAY), "hashRange")
        assertEquals(same.validateUtf8(ARRAY, ARRAY), short.validateUtf8(ARRAY, ARRAY), "validateUtf8")
        short.xorMask(0x01020304)
        same.xorMask(0x01020304)
        assertEquals(true, (0 until SIZE).all { short[it] == same[it] }, "xorMask")
    }

    /** What a bulk function finds or changes in [bytes], whose position and limit are both [at]: there is nothing between them. */
    private fun bulkOverNothing(
        kind: String,
        bytes: PlatformBuffer,
        at: Int,
    ): List<String> {
        val limit = bytes.limit()
        bytes.setLimit(SIZE)
        for (i in 0 until SIZE) bytes[i] = CONTENT
        bytes.setLimit(limit)
        val nothing = BufferFactory.managed().allocate(0.bytes)
        val answers =
            listOf(
                "contentEquals" to bytes.contentEquals(nothing),
                "contentEquals as the other" to nothing.contentEquals(bytes),
                "mismatch" to (bytes.mismatch(nothing) == -1),
                "mismatch with more" to (bytes.mismatch(source) == 0),
                "mismatch as the other" to (source.mismatch(bytes) == 0),
                "indexOf(byte)" to (bytes.indexOf(CONTENT) == -1),
                "indexOf(short)" to (bytes.indexOf(REPEATED.toShort()) == -1),
                "indexOf(int)" to (bytes.indexOf(REPEATED.toInt()) == -1),
                "indexOf(long)" to (bytes.indexOf(REPEATED) == -1),
                "readText" to (bytes.readText(0) == ""),
            )
        bytes.xorMask(0x01020304)
        bytes.fill(FILL)
        return buildList {
            for ((name, ok) in answers) if (!ok) add("$kind: $name saw bytes past the limit")
            if (bytes.position() != at || bytes.limit() != at) add("$kind: a bulk function over nothing moved the position")
            bytes.setLimit(SIZE)
            if ((0 until SIZE).any { bytes[it] != CONTENT }) add("$kind: a bulk function over nothing wrote")
            bytes.setLimit(at)
        }
    }

    private companion object {
        const val SIZE = RANGE_SIZE
        const val START = 8
        const val LIMIT = 48
        const val ARRAY = 16
        const val SHOWN = 25
        const val CONTENT: Byte = 0x61
        const val REPEATED = 0x6161616161616161L // CONTENT in every byte
        const val OUTSIDE: Byte = 0xFF.toByte() // never well-formed UTF-8, never the content
        const val OTHER: Byte = 0x22
        const val FILL: Byte = 0x07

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

/**
 * The handles of the three pools, their slices, and the runs a [ByteSegments] lends, over a pool's memory and over an app's. The memory behind
 * each is larger than the handle, so what goes past its end meets bytes and no fault.
 */
private fun pooledKinds(): List<Pair<String, PlatformBuffer>> {
    val pools =
        listOf(
            "single-threaded pool" to BufferPool(ThreadingMode.SingleThreaded, maxPoolSize = 4, defaultBufferSize = (4 * RANGE_SIZE).bytes),
            "multi-threaded pool" to BufferPool(ThreadingMode.MultiThreaded, maxPoolSize = 4, defaultBufferSize = (4 * RANGE_SIZE).bytes),
            "io pool" to BufferPool.io,
        )
    val kinds = ArrayList<Pair<String, PlatformBuffer>>()
    for ((name, pool) in pools) {
        kinds += name to pool.allocate((4 * RANGE_SIZE).bytes)
        kinds += "$name, slice" to pool.allocate((4 * RANGE_SIZE).bytes).slice(RANGE_SIZE, RANGE_SIZE) as PlatformBuffer
        val chain = ChainedWriteBuffer(pool)
        repeat(RANGE_SIZE) { chain.writeByte(1) }
        (chain.seal() as ChainSeal.Fits).segments.forEachRun { kinds += "$name, run" to it as PlatformBuffer }
    }
    val memory = BufferFactory.Default.allocate((4 * RANGE_SIZE).bytes)
    memory.setLimit(RANGE_SIZE)
    byteSegmentsOfRun(memory, RunRelease {}).forEachRun {
        kinds += "an app's run" to it as PlatformBuffer
        kinds += "an app's run, slice" to it.slice(0, RANGE_SIZE) as PlatformBuffer
    }
    return kinds
}

/** Every kind of buffer the core makes, in both byte orders, whole and as a slice of a larger one. */
private fun coreKinds(): List<Pair<String, PlatformBuffer>> {
    val big = 3 * RANGE_SIZE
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
            kinds += "$name $order" to factory.allocate(RANGE_SIZE.bytes, order)
            kinds += "$name $order, slice" to factory.allocate(big.bytes, order).slice(RANGE_SIZE, RANGE_SIZE, order)
        }
        kinds += "wrapped array $order" to BufferFactory.Default.wrap(ByteArray(RANGE_SIZE), order)
        kinds += "secure $order" to BufferFactory.managed().secure().allocate(RANGE_SIZE.bytes, order)
    }
    return kinds
}

private const val RANGE_SIZE = 64

/** What is wrong with [bytes] after its limit was set to [limit], below its position. */
internal fun pastTheLimit(
    kind: String,
    bytes: ReadBuffer,
    limit: Int,
): List<String> =
    buildList {
        if (bytes.position() != limit) add("$kind: position ${bytes.position()}, limit $limit")
        if (bytes.remaining() != 0) add("$kind: ${bytes.remaining()} remaining")
        val slices =
            listOf<Pair<String, () -> ReadBuffer>>(
                "slice()" to { bytes.slice() },
                "slice(limit, 0)" to { bytes.slice(limit, 0) },
                "slice().slice()" to { bytes.slice().slice() },
            )
        for ((name, cut) in slices) {
            val slice = cut()
            if (slice.limit() != 0 || slice.remaining() != 0) add("$kind: $name has a limit of ${slice.limit()}")
            if (slice is PlatformBuffer && slice.capacity != 0) add("$kind: $name has a capacity of ${slice.capacity}")
            for (past in listOf(1, 4096, -1, Int.MIN_VALUE)) {
                try {
                    slice.setLimit(past)
                    add("$kind: $name took a limit of $past")
                } catch (_: RuntimeException) {
                }
            }
        }
    }

/** What of the reads that take a range or an index goes through with one that does not fit [bytes], which has [limit] bytes to read. */
internal fun readsPastTheLimit(
    kind: String,
    bytes: ReadBuffer,
    limit: Int,
): List<String> {
    val ranges =
        listOf<Pair<String, (ReadBuffer, Int, Int) -> Unit>>(
            "slice" to { b, at, n -> b.slice(at, n) },
            "hashRange" to { b, at, n -> b.hashRange(at, n) },
            "crc32" to { b, at, n -> b.crc32(at, n) },
            "toHexString" to { b, at, n -> b.toHexString(at, n) },
            "validateUtf8" to { b, at, n -> b.validateUtf8(at, n) },
            "regionEquals" to { b, at, n -> b.regionEquals(at, b, 0, n) },
            "get" to { b, at, n -> b[if (n < 1) at else at + (n - 1)] },
            "getLong" to { b, at, _ -> b.getLong(maxOf(at, limit - Long.SIZE_BYTES + 1)) },
        )
    val lengths =
        listOf<Pair<String, (ReadBuffer, Int) -> Unit>>(
            "readText" to { b, n -> b.readText(n) },
            "readBytes" to { b, n -> b.readBytes(n) },
            "readByteArray" to { b, n -> b.readByteArray(n) },
        )
    val problems = ArrayList<String>()

    fun attempt(
        call: String,
        run: () -> Unit,
    ) {
        bytes.position(0)
        try {
            run()
            problems += "$kind: $call went through"
        } catch (_: RuntimeException) {
        }
        if (bytes.position() != 0 || bytes.limit() != limit) problems += "$kind: $call moved the position"
    }
    for ((at, n) in listOf(0 to limit + 4, limit - 3 to 4, limit to 4, Int.MAX_VALUE - 3 to 4, 4 to Int.MAX_VALUE - 3, -4 to 4)) {
        for ((name, run) in ranges) attempt("$name($at, $n)") { run(bytes, at, n) }
    }
    for (n in listOf(limit + 1, Int.MAX_VALUE)) for ((name, run) in lengths) attempt("$name($n)") { run(bytes, n) }
    return problems
}
