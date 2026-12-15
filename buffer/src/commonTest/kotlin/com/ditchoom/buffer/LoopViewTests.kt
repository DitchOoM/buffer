package com.ditchoom.buffer

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A loop callback's view: it reads the lent bytes while lent, and every use after [LoopView.end] throws [ViewGone], a slice a
 * codec took included; a bulk copy still reaches the lent buffer itself. In strict mode a release that lands while a read is
 * under way throws [ReleasedWhileInUse], where the generation check alone lets the read finish on released bytes.
 */
@OptIn(InternalBufferApi::class)
class LoopViewTests {
    @AfterTest
    fun strictOff() {
        StrictBorrows.enabled = false
        StrictBorrows.takeFailures()
    }

    private fun bytes(vararg values: Int): PlatformBuffer {
        val buffer = BufferFactory.Default.allocate(values.size.bytes)
        values.forEach { buffer.writeByte(it.toByte()) }
        buffer.resetForRead()
        return buffer
    }

    @Test
    fun aLentViewReadsTheLentBytesAndMovesTheLentBuffer() {
        val view = LoopView()
        val lent = bytes(0, 0, 0, 7, 1, 2)
        view.lend(lent)
        assertEquals(6, view.remaining())
        assertEquals(7, view.readInt())
        assertEquals(4, lent.position(), "the view's position is the lent buffer's")
        assertEquals(1, view.readByte())
        view.end()
    }

    @Test
    fun everyUseAfterTheEndThrowsViewGone() {
        val view = LoopView()
        view.lend(bytes(1, 2, 3, 4, 5, 6, 7, 8))
        view.end()
        assertFailsWith<ViewGone> { view.readByte() }
        assertFailsWith<ViewGone> { view.readLong() }
        assertFailsWith<ViewGone> { view[0] }
        assertFailsWith<ViewGone> { view.remaining() }
        assertFailsWith<ViewGone> { view.position(1) }
        assertFailsWith<ViewGone> { view.slice() }
        assertFailsWith<ViewGone> { view.unwrapFully() }
        assertFailsWith<ViewGone> { BufferFactory.Default.allocate(8.bytes).write(view) }
    }

    @Test
    fun aSliceACodecTookIsRefusedAfterItsFrameEvenWhileTheViewIsLentAgain() {
        val view = LoopView()
        view.lend(bytes(1, 2, 3, 4))
        val kept = view.readBytes(2) // what a codec whose value holds raw bytes does
        assertEquals(1, kept.readByte())
        view.end()
        view.lend(bytes(9, 9, 9, 9))
        assertFailsWith<ViewGone> { kept.readByte() }
        assertFailsWith<ViewGone> { kept.slice() }
        val fresh = view.slice()
        assertEquals(9, fresh.readByte())
        view.end()
        assertFailsWith<ViewGone> { fresh.readByte() }
    }

    @Test
    fun aValueThatIsTheViewItselfIsHandedOutAsThisFramesSliceAndRefusedInALaterFrame() {
        val view = LoopView()
        view.lend(bytes(1, 2, 3))
        val decoded: ReadBuffer = view // a codec whose decode returns the buffer it was given
        val kept = view.valueOf(decoded)
        assertTrue(kept !== view, "the view itself never leaves the frame")
        assertEquals(3, kept.remaining())
        assertEquals(1, kept.readByte())
        view.end()
        view.lend(bytes(7, 8, 9))
        // Without valueOf this read 7, the next frame's byte, and nothing said so.
        assertFailsWith<ViewGone> { kept.readByte() }
        view.end()
    }

    @Test
    fun anyOtherValuePassesThroughAsItIs() {
        val view = LoopView()
        view.lend(bytes(1))
        val value = "decoded"
        assertSame(value, view.valueOf(value))
        view.end()
    }

    @Test
    fun aBulkCopyReachesTheLentBufferItself() {
        val view = LoopView()
        val lent = bytes(1, 2, 3, 4, 5)
        view.lend(lent)
        assertSame<ReadBuffer>(lent, view.unwrapFully(), "a copy of the view takes the platform buffer's fast path")
        val into = BufferFactory.Default.allocate(5.bytes)
        into.write(view)
        assertEquals(5, lent.position())
        into.resetForRead()
        assertEquals(1, into.readByte())
        view.end()
    }

    @Test
    fun textIsReadThroughTheViewAndRefusedAfterIt() {
        val view = LoopView()
        view.lend(bytes('h'.code, 'i'.code))
        assertEquals("hi", view.readString(2))
        view.end()
        assertFailsWith<ViewGone> { view.readString(0) }
    }

    /** A buffer that runs [during] inside its next [readByte]: the instant a release from elsewhere would land. */
    private class ReadHook(
        private val inner: PlatformBuffer,
    ) : PlatformBuffer by inner {
        var during: (() -> Unit)? = null

        override fun readByte(): Byte {
            val hook = during
            during = null
            hook?.invoke()
            return inner.readByte()
        }
    }

    @Test
    fun withoutStrictModeAnEndDuringARunningReadIsMissedAndTheReadFinishes() {
        val view = LoopView()
        val lent = ReadHook(bytes(42))
        view.lend(lent)
        var ended = false
        lent.during = {
            view.end()
            ended = true
        }
        // The read passed the generation check before the end landed: it reads the released bytes, and nothing says so.
        assertEquals(42, view.readByte())
        assertTrue(ended)
        assertFailsWith<ViewGone> { view.readByte() }
    }

    @Test
    fun strictModeRefusesAnEndDuringARunningRead() {
        StrictBorrows.enabled = true
        val view = LoopView()
        val lent = ReadHook(bytes(42))
        view.lend(lent)
        var refused: Throwable? = null
        lent.during = { refused = runCatching { view.end() }.exceptionOrNull() }
        assertEquals(42, view.readByte())
        assertTrue(refused is ReleasedWhileInUse, "the end that raced the read: $refused")
        assertEquals(listOf(refused), StrictBorrows.takeFailures())
    }

    @Test
    fun strictModeStillThrowsViewGoneAfterTheEndAndCopiesThroughTheView() {
        StrictBorrows.enabled = true
        val view = LoopView()
        val lent = bytes(1, 2, 3)
        view.lend(lent)
        assertSame<ReadBuffer>(view, view.unwrapFully(), "strict: a bulk copy reads through the pinned view")
        val into = BufferFactory.Default.allocate(3.bytes)
        into.write(view)
        assertEquals(3, lent.position())
        view.end()
        assertFailsWith<ViewGone> { view.readByte() }
        assertEquals(emptyList(), StrictBorrows.takeFailures())
    }
}
