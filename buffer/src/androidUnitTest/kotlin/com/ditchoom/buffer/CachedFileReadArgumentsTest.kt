package com.ditchoom.buffer

import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** What [CachedFileRead.read] refuses before it asks the system, so that no answer of the system stands for it. */
@OptIn(InternalBufferApi::class)
class CachedFileReadArgumentsTest {
    /** -1 is "at the file's own position" to the system. */
    @Test
    fun aNegativeOffsetIsRefused() {
        for (offset in listOf(-1L, Long.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException> { CachedFileRead.read(0, 4096, 8, offset) }
        }
    }

    /** The answer to a length of 0 would be 0, which tells nothing about the file; a negative one is a huge one to the system. */
    @Test
    fun aLengthThatIsNotPositiveIsRefused() {
        for (length in listOf(0, -1, Int.MIN_VALUE)) {
            assertFailsWith<IllegalArgumentException> { CachedFileRead.read(0, 4096, length, 0) }
        }
    }

    @Test
    fun aGoodCallReachesTheAnswerOfTheLibrary() {
        assertEquals(CachedFileRead.NO_LIBRARY, CachedFileRead.read(0, 4096, 8, 0))
    }
}
