package com.ditchoom.buffer

import android.os.ParcelFileDescriptor
import android.system.OsConstants
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.io.RandomAccessFile
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * The native function is bound by its name alone, so nothing but these tests sees one side's arguments change without the other's: each
 * argument is one that gives another answer when it is lost, cut to 32 bits or takes another's place.
 */
@OptIn(InternalBufferApi::class)
@RunWith(AndroidJUnit4::class)
class CachedFileReadTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.filesDir

    @Before
    fun libraryIsLoaded() {
        assertTrue(CachedFileRead.load(), "the library of this module did not load")
    }

    private fun <T> withFile(block: (File, ParcelFileDescriptor) -> T): T {
        val file = File.createTempFile("cached", "read", dir)
        try {
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE).use { block(file, it) }
        } finally {
            file.delete()
        }
    }

    private fun <T> withRoom(block: (PlatformBuffer, Long) -> T): T =
        BufferFactory.deterministic().allocate(8.bytes).use { room ->
            repeat(8) { room.writeByte('.'.code.toByte()) }
            room.resetForRead()
            block(room, room.nativeMemoryAccess!!.nativeAddress)
        }

    @Test
    fun everyArgumentReachesTheCall() =
        withFile { file, open ->
            // Past 4 GiB, so an offset cut to 32 bits reads the zeros before it. The file is sparse and takes no room.
            val far = (1L shl 32) + 5
            RandomAccessFile(file, "rw").use {
                it.seek(far)
                it.write("abcdef".toByteArray())
            }
            withRoom { room, address ->
                val got = CachedFileRead.read(open.fd, address + 2, 3, far + 1)
                assumeTrue("this system has no such read", got != CachedFileRead.NOT_SUPPORTED && got != -OsConstants.EOPNOTSUPP.toLong())
                assertEquals(3, got)
                assertEquals("..bcd...", room.readText(8))
            }
        }

    /** Past the last byte the answer is 0, which is no word on the end, and no byte of the room is touched. */
    @Test
    fun pastTheLastByteNothingIsTold() =
        withFile { file, open ->
            file.writeText("abc")
            withRoom { room, address ->
                val some = CachedFileRead.read(open.fd, address, 8, 0)
                assumeTrue("this system has no such read", some != CachedFileRead.NOT_SUPPORTED && some != -OsConstants.EOPNOTSUPP.toLong())
                assertEquals(3, some)
                assertEquals(CachedFileRead.NOTHING_TOLD, CachedFileRead.read(open.fd, address, 8, 3))
                assertEquals("abc.....", room.readText(8))
            }
        }

    /**
     * The second half of the file was never written and never read, so it need not be in memory. What the answer is there depends on the
     * kernel (`-EAGAIN`, fewer bytes than asked, or all of them); that it is one of these, that it counts the bytes that came and that no other
     * byte of the room is touched does not. A normal read brings the half in, and then the same call has every byte.
     */
    @Test
    fun aPartThatIsNotInMemoryIsAShortReadOrAgain() =
        withFile { file, open ->
            val half = 1 shl 18
            RandomAccessFile(file, "rw").use {
                it.write(ByteArray(half) { 'a'.code.toByte() })
                it.setLength(2L * half)
            }
            val again = -OsConstants.EAGAIN.toLong()
            withRoom { room, address ->
                val across = CachedFileRead.read(open.fd, address, 8, half - 4L)
                assumeTrue(
                    "this system has no such read",
                    across != CachedFileRead.NOT_SUPPORTED && across != -OsConstants.EOPNOTSUPP.toLong(),
                )
                assertTrue(across in 1L..8L || across == again, "$across")
                val came = maxOf(across, 0L).toInt()
                assertEquals(("aaaa" + "\u0000".repeat(4)).take(came) + ".".repeat(8 - came), room.readText(8))
            }
            withRoom { _, address ->
                val behind = CachedFileRead.read(open.fd, address, 8, half + 65_536L)
                assertTrue(behind in 0L..8L || behind == again, "$behind")
            }
            RandomAccessFile(file, "r").use { it.readFully(ByteArray(2 * half)) }
            withRoom { room, address ->
                assertEquals(8, CachedFileRead.read(open.fd, address, 8, half - 4L))
                assertEquals("aaaa" + "\u0000".repeat(4), room.readText(8))
            }
        }

    /** The system takes -1 as "at the file's own position", which another reader of the descriptor moves. */
    @Test
    fun aNegativeOffsetIsRefused() =
        withFile { file, open ->
            file.writeText("bytes")
            withRoom { room, address ->
                for (offset in listOf(-1L, Long.MIN_VALUE)) {
                    assertFailsWith<IllegalArgumentException> { CachedFileRead.read(open.fd, address, 5, offset) }
                }
                assertEquals("........", room.readText(8))
            }
        }

    @Test
    fun loadingAgainIsHarmless() {
        assertTrue(CachedFileRead.load())
        assertTrue(CachedFileRead.load())
    }

    @Test
    fun aDescriptorThatIsNotOpenIsAnAnswerAndNoCrash() =
        withRoom { _, address ->
            val got = CachedFileRead.read(-1, address, 8, 0)
            assertTrue(got == -OsConstants.EBADF.toLong() || got == CachedFileRead.NOT_SUPPORTED, "$got")
        }

    @Test
    fun memoryThatIsNotThereIsAnAnswerAndNoCrash() =
        withFile { file, open ->
            file.writeText("bytes")
            val got = CachedFileRead.read(open.fd, 0, 5, 0)
            assertTrue(got < 0, "$got")
        }
}
