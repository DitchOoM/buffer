package com.ditchoom.buffer.codec.processor

import com.tschuchort.compiletesting.JvmCompilationResult
import com.tschuchort.compiletesting.KotlinCompilation
import com.tschuchort.compiletesting.SourceFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The packed value class prototype: the generated text is what a person would write, its accessors
 * agree with its constructor over the edge values, the bytes are the parts in declaration order, and
 * an encode plus a decode allocates nothing once warm. The generated source is compiled for real.
 */
class PackedValueClassPrototypeTest {
    private val reading =
        PackedLayout(
            "test",
            "Reading",
            listOf(PackedPart.Float32("celsius"), PackedPart.IntBits("atSeconds", 32, signed = true)),
        )

    private val header =
        PackedLayout(
            "test",
            "Header",
            listOf(
                PackedPart.IntBits("type", 4, signed = false),
                PackedPart.Flag("retain"),
                PackedPart.IntBits("level", 3, signed = true),
                PackedPart.IntBits("id", 8, signed = false),
            ),
        )

    @Test
    fun theGeneratedTextIsReadable() {
        assertEquals(
            """
            @JvmInline
            value class Reading(val packed: Long) {
                constructor(
                    celsius: Float,
                    atSeconds: Int,
                ) : this(
                    ((celsius.toRawBits().toLong() and 0xFFFFFFFFL) shl 32) or
                        (atSeconds.toLong() and 0xFFFFFFFFL),
                )

                val celsius: Float
                    get() = Float.fromBits((packed ushr 32).toInt())

                val atSeconds: Int
                    get() = packed.toInt()
            }
            """.trimIndent(),
            reading
                .render()
                .lines()
                .dropWhile {
                    it != "@JvmInline"
                }.takeWhile { it != "object ReadingCodec : Codec<Reading> {" }
                .joinToString("\n")
                .trim(),
        )
    }

    @Test
    fun wholeBytePartsWriteTheSameBytesAsTheFieldsInOrder() {
        val out = run(reading.render(), "Reading(-1.5f, -7)")
        // 0xBFC00000 is -1.5f; -7 is 0xFFFFFFF9.
        assertEquals("BFC00000FFFFFFF9", out)
    }

    @Test
    fun partsComeBackAsWritten() {
        val out = call(reading.render(), "return Reading(Float.NaN, Int.MIN_VALUE).let { \"\${it.celsius.toRawBits()} \${it.atSeconds}\" }")
        assertEquals("2143289344 -2147483648", out)
    }

    @Test
    fun smallPartsKeepTheirSignAndPosition() {
        // type 0xA, retain set, level -3 (0b101), id 200: 1010 1 101 11001000
        val out = run(header.render(), "Header(10, true, -3, 200)")
        assertEquals("ADC8", out)
        val back = call(header.render(), "return Header(10, true, -3, 200).let { \"\${it.type} \${it.retain} \${it.level} \${it.id}\" }")
        assertEquals("10 true -3 200", back)
    }

    @Test
    fun aValueOutsideItsWidthIsRefusedNotMasked() {
        val result = compile(header.render() + "\nfun bad() = Header(16, false, 0, 0)\nfun bad2() = Header(0, false, 4, 0)\n")
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val file = result.classLoader.loadClass("test.Test0Kt")
        for ((name, text) in listOf("bad" to "type is 16, outside 0..15", "bad2" to "level is 4, outside -4..3")) {
            val e = assertFailsWith<java.lang.reflect.InvocationTargetException> { file.getMethod(name).invoke(null) }
            assertTrue(e.cause?.message?.contains(text) == true, "$name: ${e.cause}")
        }
    }

    @Test
    fun layoutsThatAreAmbiguousAreRefused() {
        val gap = assertFailsWith<IllegalArgumentException> { PackedLayout("t", "X", listOf(PackedPart.Flag("a"))) }
        assertTrue(gap.message!!.contains("add up to 1 bits; they must add up to 8, 16, 32 or 64"), gap.message)
        val twice =
            assertFailsWith<IllegalArgumentException> {
                PackedLayout("t", "X", List(8) { PackedPart.Flag("a") })
            }
        assertTrue(twice.message!!.contains("declares `a` twice"), twice.message)
        assertFailsWith<IllegalArgumentException> { PackedPart.IntBits("u", 32, signed = false) }
    }

    @Test
    fun encodeAndDecodeAllocateNothingOnceWarm() {
        val driver =
            """
            package test

            import com.ditchoom.buffer.BufferFactory
            import com.ditchoom.buffer.Default
            import com.ditchoom.buffer.bytes
            import com.ditchoom.buffer.codec.DecodeContext
            import com.ditchoom.buffer.codec.EncodeContext

            object Driver {
                private val buf = BufferFactory.Default.allocate(8.bytes)

                @JvmStatic
                fun allocated(iterations: Int): Long {
                    val mx = java.lang.management.ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
                    val id = Thread.currentThread().threadId()
                    var sink = 0L
                    repeat(WARMUP) { sink += once(it) }
                    val before = mx.getThreadAllocatedBytes(id)
                    for (i in 0 until iterations) sink += once(i)
                    val after = mx.getThreadAllocatedBytes(id)
                    check(sink != 1L)
                    return after - before
                }

                private fun once(i: Int): Long {
                    buf.resetForWrite()
                    ReadingCodec.encode(buf, Reading(1.5f, i), EncodeContext.Empty)
                    buf.resetForRead()
                    val r = ReadingCodec.decode(buf, DecodeContext.Empty)
                    return r.packed + r.atSeconds
                }

                private const val WARMUP = 200_000
            }
            """.trimIndent()
        val result = compile(reading.render(), driver)
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        val allocated = result.classLoader.loadClass("test.Driver").getMethod("allocated", Int::class.java)
        val bytes = allocated.invoke(null, 1_000_000) as Long
        // 1,000,000 encodes and decodes; the only bytes are the measuring calls' own.
        assertTrue(bytes < 4096, "allocated $bytes bytes over 1,000,000 encode+decode round trips")
    }

    private fun compile(vararg sources: String): JvmCompilationResult =
        KotlinCompilation()
            .apply {
                this.sources = sources.mapIndexed { i, text -> SourceFile.kotlin("Test$i.kt", text) }
                inheritClassPath = true
                messageOutputStream = System.out
            }.compile()

    /** Encodes the value `expr` and returns its bytes as hex. */
    private fun run(
        generated: String,
        expr: String,
    ): String {
        val codec = if (expr.startsWith("Reading")) "ReadingCodec" else "HeaderCodec"
        return call(
            generated,
            """
            val buf = BufferFactory.Default.allocate(16.bytes)
            $codec.encode(buf, $expr, EncodeContext.Empty)
            buf.resetForRead()
            return buildString { while (buf.remaining() > 0) append(buf.readByte().toUByte().toString(16).padStart(2, '0')) }.uppercase()
            """.trimIndent(),
        )
    }

    /** Compiles `generated` with a helper whose body is `body`, and returns the helper's String. */
    private fun call(
        generated: String,
        body: String,
    ): String {
        val helper =
            "package test\n" +
                "import com.ditchoom.buffer.BufferFactory\n" +
                "import com.ditchoom.buffer.Default\n" +
                "import com.ditchoom.buffer.bytes\n" +
                "import com.ditchoom.buffer.codec.EncodeContext\n" +
                "fun result(): String {\n$body\n}\n"
        val result = compile(generated, helper)
        assertEquals(KotlinCompilation.ExitCode.OK, result.exitCode, result.messages)
        return result.classLoader
            .loadClass("test.Test1Kt")
            .getMethod("result")
            .invoke(null) as String
    }
}
